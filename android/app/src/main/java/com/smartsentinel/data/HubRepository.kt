package com.smartsentinel.data

import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.smartsentinel.ghome.DemoHomeBridge
import com.smartsentinel.ghome.GoogleHomeBridge
import com.smartsentinel.notify.AlertNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.sin

/**
 * Single source of truth for the hub: finds a route to it, polls its state every 2 s while anyone is
 * watching (the app on screen, or the background monitor), turns new hub events into notifications,
 * and forwards Google Home states to the hub's OLED.
 *
 * Route order: home network address (saved or found by mDNS) → the hub's own Wi-Fi (192.168.4.1,
 * works with the router down) → the remote address (port forward), if set → the Cloudflare Worker the
 * hub is linked to (works from anywhere, nothing to set up on the router).
 */
class HubRepository(
    private val store: SettingsStore,
    private val discovery: HubDiscovery,
    private val notifier: AlertNotifier,
    private val scope: CoroutineScope,
    /** The real Google Home connection (Google Home APIs); demo mode swaps in sample devices. */
    val googleHome: GoogleHomeBridge,
    /** Phonemes of device names for the hub's voice commands. */
    private val g2p: EspG2p,
) {
    val settings: StateFlow<Settings> = store.settings.stateIn(scope, SharingStarted.Eagerly, Settings())

    private val _link = MutableStateFlow<Link>(Link.Connecting)
    val link: StateFlow<Link> = _link.asStateFlow()

    private val _state = MutableStateFlow<HubState?>(null)
    val state: StateFlow<HubState?> = _state.asStateFlow()

    private val _events = MutableStateFlow<List<HubEvent>>(emptyList())
    val events: StateFlow<List<HubEvent>> = _events.asStateFlow()

    private val _discovered = MutableStateFlow<Set<String>>(emptySet())
    val discovered: StateFlow<Set<String>> = _discovered.asStateFlow()

    private val demoHome = DemoHomeBridge()
    val home: StateFlow<GoogleHomeBridge> = settings.map { if (it.demo) demoHome else googleHome }
        .stateIn(scope, SharingStarted.Eagerly, googleHome)

    private val watchers = MutableStateFlow(0)
    private val foregroundWatchers = MutableStateFlow(0)
    private var base: String? = null
    private var route: Route? = null
    private var routeFor: Settings? = null
    private var routeAt = 0L
    private var lastEventId = -1L
    private var lastBoot: Long? = null
    private var lastPushed: Pair<Pair<List<HomeDevice>, Map<String, String>>, Long>? = null
    private var lastCmdSeq = -1L
    private var lastCmdBoot: Long? = null

    init {
        scope.launch {
            watchers.map { it > 0 }.collectLatest { active ->
                if (active) coroutineScope {
                    launch { discovery.hosts().catch { }.collect { _discovered.value = it } }
                    pollLoop()
                }
            }
        }
    }

    /** Start watching; [foreground] polls faster. Pair every call with [release]. */
    fun acquire(foreground: Boolean) {
        watchers.update { it + 1 }
        if (foreground) foregroundWatchers.update { it + 1 }
    }

    fun release(foreground: Boolean) {
        watchers.update { (it - 1).coerceAtLeast(0) }
        if (foreground) foregroundWatchers.update { (it - 1).coerceAtLeast(0) }
    }

    private fun api(s: Settings = settings.value) = SentinelApi(base ?: "", s.token, s.tlsPin, publicTls = route == Route.CLOUD)

    private suspend fun pollLoop() {
        var failures = 0
        while (true) {
            val s = settings.value
            when {
                s.demo -> { demoTick(); delay(2000); continue }
                !s.paired -> { _link.value = Link.NotPaired; _state.value = null; delay(1000); continue }
            }
            // Away from home, look for a closer route once a minute, so coming home switches back to the LAN.
            val away = route == Route.REMOTE || route == Route.CLOUD
            if (base == null || (away && System.currentTimeMillis() - routeAt > 60_000) ||
                routeFor?.let { it.homeHost != s.homeHost || it.remoteHost != s.remoteHost || it.cloudHost != s.cloudHost || it.token != s.token } == true) {
                if (_link.value !is Link.Online) _link.value = Link.Connecting
                findRoute(s)
                routeFor = s
                routeAt = System.currentTimeMillis()
            }
            val b = base
            if (b == null) {
                _link.value = Link.Offline(null)
                delay(3000)
                continue
            }
            try {
                val st = api(s).state()
                _state.value = st
                _link.value = Link.Online(route ?: Route.HOME_NETWORK, b)
                if (st.cloudHost.isNotEmpty() && st.cloudHost != s.cloudHost) store.setCloudHost(st.cloudHost)
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                android.util.Log.w("Sentinel", "state: HTTP ${e.code}")
                if (e.code == 401) _link.value = Link.Unauthorized
                delay(3000)
                continue
            } catch (e: Exception) {
                android.util.Log.w("Sentinel", "state failed", e)
                // One lost reply is not a lost hub: try the same address again before looking for a new one.
                if (++failures >= 2) { base = null; _link.value = Link.Offline(e.message) }
                delay(1000)
                continue
            }
            // Follow-up work: a failure here means that step failed, not that the hub is gone.
            _state.value?.let { st ->
                for (step in listOf<suspend () -> Unit>({ syncEvents(st, s) }, { runVoiceCommand(st) }, { pushHome(st) })) {
                    try { step() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        android.util.Log.w("Sentinel", "after state", e)
                    }
                }
            }
            // Through the Worker each poll is a request on the free plan's daily quota: poll less often.
            val fg = foregroundWatchers.value > 0
            // While the hub listens for a voice command, look often so a device command runs at once.
            val voiceBusy = _state.value?.voice?.listening == true && route != Route.CLOUD
            delay(if (voiceBusy) 300 else if (route == Route.CLOUD) (if (fg) 3000 else 15_000) else (if (fg) 2000 else 5000))
        }
    }

    private fun url(host: String) = if (host.startsWith("http")) host.trimEnd('/') else "http://${host.trimEnd('/')}"

    /** The remote address goes through the router's port forward to the hub's HTTPS port. */
    private fun remoteUrl(host: String) = if (host.startsWith("http")) host.trimEnd('/') else "https://${host.trimEnd('/')}"

    private suspend fun findRoute(s: Settings) {
        val candidates = buildList {
            if (s.homeHost.isNotBlank()) add(s.homeHost to Route.HOME_NETWORK)
            _discovered.value.forEach { add(it to Route.HOME_NETWORK) }
            add(HUB_WIFI_HOST to Route.HUB_WIFI)
            if (s.remoteHost.isNotBlank()) add(s.remoteHost to Route.REMOTE)
            if (s.cloudHost.isNotBlank()) add(s.cloudHost to Route.CLOUD)
        }.distinctBy { it.first }
        for ((host, r) in candidates) {
            val u = when (r) { Route.REMOTE -> remoteUrl(host); Route.CLOUD -> "https://${host.trimEnd('/')}"; else -> url(host) }
            // The Worker forwards nothing without a token, so the token goes along there; the hub checks it.
            val info = runCatching {
                when (r) {
                    Route.CLOUD -> SentinelApi(u, s.token, publicTls = true).info(10_000)
                    Route.REMOTE -> SentinelApi(u, null, s.tlsPin).info(5000)
                    else -> SentinelApi(u, null, s.tlsPin).info(1500)
                }
            }.getOrNull() ?: continue
            if (s.hubMac.isNotEmpty() && !info.mac.equals(s.hubMac, ignoreCase = true)) continue  // a different hub
            base = u
            route = r
            // The router may hand the hub a new IP; remember the one mDNS found.
            if (r == Route.HOME_NETWORK && host != s.homeHost) store.setHomeHost(host)
            return
        }
        base = null
        route = null
    }

    private suspend fun syncEvents(st: HubState, s: Settings) {
        // Hub restarted: ids start again from 1, so everything it has now is new.
        if (lastBoot != null && st.boot != lastBoot && lastEventId >= 0) lastEventId = 0
        lastBoot = st.boot
        if (st.lastEvent < lastEventId) lastEventId = 0
        if (st.lastEvent == lastEventId) return
        val first = lastEventId < 0
        val since = if (first) 0 else lastEventId
        val now = System.currentTimeMillis()
        val fresh = api(s).events(since).events.map { HubEvent(it.id, it.type, it.active, it.value, it.time?.times(1000) ?: (now - it.ago * 1000)) }
        lastEventId = st.lastEvent
        _events.update { (fresh.reversed() + it).distinctBy { e -> e.atMillis to e.id }.take(100) }
        if (!first && s.alerts) fresh.filter { it.active && it.type in ALERT_TYPES }.forEach { notifier.notify(it) }
    }

    // The hub shows these devices and listens for "turn on <name>": the name is the one given on the hub
    // if there is one, else Google Home's; its phonemes come from EspG2p.
    private suspend fun pushHome(st: HubState) {
        val devices = home.value.devices.value
        val aliases = st.ghome.associate { it.id to it.alias }
        val phonemes = devices.take(8).mapNotNull { d ->
            val spoken = aliases[d.id]?.takeIf { it.isNotEmpty() } ?: d.name
            g2p.phonemes(spoken)?.let { d.id to it }
        }.toMap()
        val payload = devices to phonemes
        val last = lastPushed
        val now = System.currentTimeMillis()
        // Google Home's list is empty for a moment while it reloads (after switching a device too):
        // never send that, or the hub's screen loses its devices.
        if (devices.isEmpty()) return
        // The hub forgets the list when it restarts (or a name changed there): send again if it differs.
        val hubHas = st.ghome.map { it.id } == devices.take(8).map { it.id } && st.ghome.all { it.voice == (it.id in phonemes) }
        if (last != null && last.first == payload && hubHas && now - last.second < 60_000) return
        runCatching { api().pushGoogleHome(devices, phonemes) }.onSuccess { lastPushed = payload to now }
    }

    // A voice command the hub heard ("turn on the fan"): switch the device through Google Home, then tell
    // the hub how it went so its screen shows a tick or a cross.
    private fun runVoiceCommand(st: HubState) {
        val c = st.cmd ?: return
        if (lastCmdBoot == st.boot && c.seq == lastCmdSeq) return
        lastCmdBoot = st.boot
        lastCmdSeq = c.seq
        val api = api()
        scope.launch {
            val ok = runCatching { home.value.setOn(c.id, c.on) }.isSuccess
            runCatching { api.commandDone(c.seq, ok) }
        }
    }

    suspend fun setHomeAlias(id: String, name: String): String? {
        if (settings.value.demo) return null
        return act { it.setHomeAlias(id, name); it.state() }
    }

    // ---------- actions (return null on success, or an error message) ----------

    private suspend fun act(block: suspend (SentinelApi) -> HubState?): String? {
        if (base == null) return "offline"
        return try {
            block(api())?.let { _state.value = it }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            Regex("\"error\":\"([a-z_]+)\"").find(e.message ?: "")?.groupValues?.get(1) ?: "http_${e.code}"
        } catch (e: Exception) {
            e.message ?: "error"
        }
    }

    suspend fun setOutput(id: String, on: Boolean? = null, color: String? = null): String? {
        if (settings.value.demo) {
            _state.update { st -> st?.copy(outputs = st.outputs.map { if (it.id == id) it.copy(on = on ?: it.on, color = color ?: it.color) else it }, camera = if (id == "cam_light") st.camera.copy(light = on) else st.camera) }
            return null
        }
        return act { it.setOutput(id, on, color) }
    }

    suspend fun setDisplay(fields: JsonObject): String? {
        if (settings.value.demo) {
            _state.update { st ->
                st?.copy(display = demoDisplay(st.display, fields), weather = demoWeather(st.weather, fields))
            }
            return null
        }
        return act { it.setDisplay(fields) }
    }

    /** The Tap button's gestures; see SentinelApi.tap and hold. */
    suspend fun tap(taps: Int): String? = if (settings.value.demo) null else act { it.tap(taps); null }
    suspend fun hold(kind: String): String? = if (settings.value.demo) null else act { it.hold(kind); null }

    suspend fun setVoice(fields: JsonObject): String? {
        if (settings.value.demo) {
            _state.update { st -> st?.copy(voice = demoVoice(st.voice, fields)) }
            return null
        }
        if (base == null) return "offline"
        return try {
            val v = api().setVoice(fields)
            _state.update { it?.copy(voice = v) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            Regex("\"error\":\"([a-z_]+)\"").find(e.message ?: "")?.groupValues?.get(1) ?: "http_${e.code}"
        } catch (e: Exception) {
            e.message ?: "error"
        }
    }

    private fun demoVoice(v: Voice, f: JsonObject): Voice {
        fun int(k: String) = f[k]?.jsonPrimitive?.intOrNull
        fun bool(k: String) = f[k]?.jsonPrimitive?.booleanOrNull
        return v.copy(
            on = bool("on") ?: v.on, word = int("word") ?: v.word, sens = int("sens") ?: v.sens,
            match = bool("match") ?: v.match, strict = int("strict") ?: v.strict, boost = int("boost") ?: v.boost,
            enrolling = bool("enroll") ?: v.enrolling, spot = int("spot") ?: v.spot,
            samples = if (bool("clear") == true) 0 else v.samples,
            spots = if (bool("clear") == true) List(8) { 0 } else v.spots,
            model = if (bool("on") == true) "ready" else v.model,
        )
    }

    /**
     * The hub's voice status while something collects it (the voice screens), for the live microphone
     * level: every 300 ms at home, every second through the cloud link.
     */
    fun voiceLive(): Flow<Voice> = link.flatMapLatest { l ->
        if (settings.value.demo) return@flatMapLatest state.map { it?.voice ?: Voice() }
        if (base == null) return@flatMapLatest emptyFlow()
        flow {
            while (true) {
                try {
                    val v = api().voice()
                    _state.update { it?.copy(voice = v) }
                    emit(v)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                delay(if (route == Route.CLOUD) 1000 else 300)
            }
        }
    }

    private fun demoWeather(w: Weather, f: JsonObject): Weather {
        val p = { k: String -> f[k]?.jsonPrimitive }
        val lat = p("wxLat")?.doubleOrNull
        val lon = p("wxLon")?.doubleOrNull
        return if (lat != null && lon != null) w.copy(auto = false, lat = lat, lon = lon, place = p("wxPlace")?.content ?: "")
        else w.copy(on = p("weather")?.booleanOrNull ?: w.on, auto = p("wxAuto")?.booleanOrNull ?: w.auto,
            place = if (p("wxAuto")?.booleanOrNull == true) "Bangkok" else w.place)
    }

    /** What the hub would do with [f], for demo mode. */
    private fun demoDisplay(d: Display, f: JsonObject): Display {
        fun int(k: String) = f[k]?.jsonPrimitive?.intOrNull
        fun bool(k: String) = f[k]?.jsonPrimitive?.booleanOrNull
        var cal = d.cal
        int("calAdd")?.let { b -> cal = (cal.filter { kotlin.math.abs(it.light - d.light) > 40 } + CalPoint(d.light, b)).sortedBy { it.light }.take(20) }
        int("calDelete")?.let { i -> cal = cal.filterIndexed { j, _ -> j != i } }
        if (bool("calClear") == true) cal = emptyList()
        return d.copy(
            pageSeconds = int("pageSeconds") ?: d.pageSeconds,
            page = if (bool("next") == true) (d.page + 1) % 3 else d.page,
            on = bool("screen") ?: if (bool("next") == true) true else d.on,
            sleepSeconds = int("sleepSeconds") ?: d.sleepSeconds,
            wakeMm = int("wakeMm") ?: d.wakeMm,
            handOffSeconds = int("handOffSeconds") ?: d.handOffSeconds,
            seconds = bool("seconds") ?: d.seconds,
            wakeToMain = bool("wakeToMain") ?: d.wakeToMain,
            pixelShift = bool("pixelShift") ?: d.pixelShift,
            tofFrom = int("tofFrom") ?: d.tofFrom,
            tofTo = int("tofTo") ?: d.tofTo,
            autoBrightness = bool("autoBrightness") ?: d.autoBrightness,
            brightness = int("brightness") ?: d.brightness,
            cal = cal,
            tap = bool("tap") ?: d.tap,
            aod = bool("aod") ?: d.aod,
            aodItems = int("aodItems") ?: d.aodItems,
            aodFrom = int("aodFrom") ?: d.aodFrom,
            aodTo = int("aodTo") ?: d.aodTo,
            aodSeconds = int("aodSeconds") ?: d.aodSeconds,
        )
    }

    /** History for the charts; demo mode makes up a smooth week. Null when the hub cannot be reached. */
    suspend fun history(hours: Int): HistoryResponse? {
        if (settings.value.demo) {
            val now = System.currentTimeMillis() / 1000 / 300 * 300
            val n = hours * 12
            return HistoryResponse(300, List(n) { i ->
                val t = now - (n - 1 - i) * 300L
                val day = 2 * Math.PI * (t % 86400) / 86400.0
                listOf(t.toDouble(), 29.0 + 2.5 * sin(day - 2.0), 60.0 - 8 * sin(day - 2.0), 28.0 + 14 * sin(day + 0.5) + 6 * sin(i / 40.0),
                    31.0 + 4 * sin(day - 2.2), 70.0 - 15 * sin(day - 2.2))
            })
        }
        val b = base ?: return null
        return runCatching { SentinelApi(b, settings.value.token, settings.value.tlsPin).history(hours) }.getOrNull()
    }

    suspend fun setThresholds(t: Thresholds): String? {
        if (settings.value.demo) { _state.update { it?.copy(thresholds = t) }; return null }
        return act { it.setThresholds(t) }
    }

    suspend fun cameraControl(query: String): String? {
        if (settings.value.demo) {
            Regex("res=([a-z]+)").find(query)?.let { m -> _state.update { it?.copy(camera = it.camera.copy(res = m.groupValues[1])) } }
            return null
        }
        return act { it.cameraControl(query); null }
    }

    suspend fun snapshot(): Bitmap? = if (settings.value.demo) demoFrame(0) else runCatching { api().snapshot() }.getOrNull()

    suspend fun setHomeDevice(id: String, on: Boolean) = home.value.setOn(id, on)

    /** Live camera frames while the hub is reachable; restarts when the route changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cameraFrames(): Flow<Bitmap> = link.map { l -> l }.flatMapLatest { l ->
        when (l) {
            is Link.Demo -> flow { var i = 0; while (true) { emit(demoFrame(i++)); delay(100) } }
            // The Worker can't carry the MJPEG stream; through it the live view is a still every second.
            is Link.Online -> if (l.route == Route.CLOUD) flow {
                val api = SentinelApi(l.base, settings.value.token, publicTls = true)
                while (true) { api.snapshot()?.let { emit(it) }; delay(1000) }
            } else SentinelApi(l.base, settings.value.token, settings.value.tlsPin).stream()
            else -> emptyFlow()
        }
    }

    /**
     * The hub's OLED as it is now, for the app to draw pixel for pixel. At home a live stream (every
     * frame of every animation); through the Worker, which can't carry a stream, a frame every 0.5 s.
     * Reconnects after an error, and restarts when the route changes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun oledFrames(): Flow<OledFrame> = link.flatMapLatest { l ->
        when (l) {
            is Link.Online -> flow {
                val api = if (l.route == Route.CLOUD) SentinelApi(l.base, settings.value.token, publicTls = true)
                else SentinelApi(l.base, settings.value.token, settings.value.tlsPin)
                // At home the stream sends every frame the panel gets. If it cannot start (the hub allows 3
                // viewers), single frames every 100 ms keep the picture going until the stream works again.
                while (true) {
                    try {
                        if (l.route == Route.CLOUD) while (true) { api.oledFrame()?.let { emit(it) }; delay(500) }
                        else api.oledStream().collect { emit(it) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    repeat(20) {
                        try { api.oledFrame()?.let { emit(it) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
                        delay(100)
                    }
                }
            }
            else -> emptyFlow()
        }
    }

    /** Pair with the code shown on the OLED. Returns null on success, or an error key. */
    suspend fun pair(host: String, code: String): String? {
        val b = url(host)
        return try {
            val info = SentinelApi(b, null).info(3000)
            val r = SentinelApi(b, null).pair(code)
            store.savePairing(host, r.token, info.mac.ifEmpty { r.mac }, r.tls.ifEmpty { info.tls })
            base = b
            route = if (host == HUB_WIFI_HOST) Route.HUB_WIFI else Route.HOME_NETWORK
            routeFor = null
            lastEventId = -1
            null
        } catch (e: HttpException) {
            Regex("\"error\":\"([a-z_]+)\"").find(e.message ?: "")?.groupValues?.get(1) ?: "http_${e.code}"
        } catch (e: Exception) {
            "unreachable"
        }
    }

    suspend fun forget() {
        store.forgetHub()
        base = null
        _state.value = null
        _events.value = emptyList()
        lastEventId = -1
    }

    suspend fun setDemo(on: Boolean) {
        store.setDemo(on)
        _state.value = null
        _events.value = emptyList()
        lastEventId = -1
        base = null
        demoT = 0
        _link.value = Link.Connecting
    }

    // ---------- demo mode ----------

    private var demoT = 0

    private fun demoTick() {
        _link.value = Link.Demo
        val t = demoT++
        val temp = 30.0 + 1.5 * sin(t / 15.0)
        val hum = 62.0 + 6 * sin(t / 25.0)
        val prev = _state.value
        _state.value = HubState(
            fw = "1.0.0", uptime = 3600L + t * 2,
            sensor = Sensor(Math.round(temp * 10) / 10.0, Math.round(hum).toDouble(), 1, true),
            outputs = prev?.outputs?.takeIf { it.isNotEmpty() } ?: listOf(
                HubOutput("led", "RGB LED", true, "#FFB347"),
                HubOutput("out2", "Output 2 (GPIO 6)", true, gpio = 6),
            ),
            camera = prev?.camera ?: Camera(true, "vga", "OV3660", false, 1, 0, 12),
            alerts = if (temp > 31.2) listOf("temp_high") else emptyList(),
            thresholds = prev?.thresholds ?: Thresholds(tempHigh = 31.0),
            wifi = Wifi("MyHomeWiFi", true, -48, "192.168.1.20", "SmartSentinel-A1B2"),
            lastEvent = 3,
            display = prev?.display ?: Display(),
            weather = prev?.weather ?: Weather(place = "Bangkok", temp = 32.0, code = 2),
            air = Air(pm25 = 31.4, aqi = 92, age = 600),
            matter = prev?.matter ?: MatterInfo(running = true, code = "34970112332", qr = "https://project-chip.github.io/connectedhomeip/qrcode.html?data=MT%3AY.K9042C00KA0648G00"),
            historyPoints = 2016,
        )
        if (_events.value.isEmpty()) {
            val now = System.currentTimeMillis()
            _events.value = listOf(
                HubEvent(3, "temp_high", true, 31.4, now - 4 * 60_000),
                HubEvent(2, "hum_high", false, 78.0, now - 52 * 60_000),
                HubEvent(1, "paired", true, 0.0, now - 3 * 3600_000),
            )
        }
    }

    private val demoPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun demoFrame(i: Int): Bitmap {
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val shift = (i % 200) * 3f
        demoPaint.shader = LinearGradient(shift, 0f, 640f + shift, 480f, 0xFF2D4A6B.toInt(), 0xFF9CB8D9.toInt(), Shader.TileMode.MIRROR)
        c.drawRect(0f, 0f, 640f, 480f, demoPaint)
        demoPaint.shader = null
        demoPaint.color = 0xFFFFFFFF.toInt()
        demoPaint.textSize = 28f
        c.drawText("DEMO  OV3660  640x480", 24f, 452f, demoPaint)
        return bmp
    }

    companion object {
        const val HUB_WIFI_HOST = "192.168.4.1"
        val ALERT_TYPES = setOf("temp_high", "temp_low", "hum_high", "hum_low", "sensor_fault", "camera_offline", "auth_lock")
    }
}
