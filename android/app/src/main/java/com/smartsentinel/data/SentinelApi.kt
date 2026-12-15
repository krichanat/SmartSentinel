package com.smartsentinel.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

class HttpException(val code: Int, message: String) : IOException(message)

/**
 * What the hub's OLED shows right now: the U8g2 buffer as the hub sent it to the panel (8 rows of 128
 * bytes, each byte 8 pixels tall, bit 0 on top), the panel's contrast (0..255) and whether it is powered.
 */
class OledFrame(val power: Boolean, val level: Int, val seq: Int, val pixels: ByteArray) {
    fun lit(x: Int, y: Int): Boolean = (pixels[(y shr 3) * 128 + x].toInt() shr (y and 7)) and 1 != 0

    companion object {
        const val LEN = 8 + 1024
        /** A powered-down panel, shown until the first real frame arrives. */
        val DARK = OledFrame(false, 0, 0, ByteArray(1024))
        fun parse(b: ByteArray): OledFrame? {
            if (b.size < LEN || b[0] != 'O'.code.toByte() || b[1] != 'L'.code.toByte()) return null
            val seq = (b[4].toInt() and 0xff) or ((b[5].toInt() and 0xff) shl 8) or ((b[6].toInt() and 0xff) shl 16) or ((b[7].toInt() and 0xff) shl 24)
            return OledFrame(b[2].toInt() != 0, b[3].toInt() and 0xff, seq, b.copyOfRange(8, LEN))
        }
    }
}

/**
 * Thin HTTP client for the hub's REST API (plain HttpURLConnection, no extra libraries).
 * [base] is like "http://192.168.1.50" at home or "https://myhome.ddns.net:8443" through the router's
 * port forward. Every call except info/pair sends the bearer token.
 *
 * HTTPS: the hub has a self-signed certificate, so instead of a certificate authority the app checks
 * that the server's certificate SHA-256 equals [pin], learnt when pairing on the home network.
 * Any other certificate (a man in the middle) is refused before the token is sent.
 */
class SentinelApi(
    private val base: String,
    private val token: String?,
    private val pin: String = "",
    /** Through the Cloudflare Worker: a normal public certificate, checked the usual way (no pin). */
    private val publicTls: Boolean = false,
) {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private fun open(path: String, timeoutMs: Int = 4000): HttpURLConnection =
        (URL(base + path).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection && !publicTls) {
                sslSocketFactory = pinnedFactory(pin)
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }  // identity comes from the pin
            }
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            useCaches = false
            token?.let { setRequestProperty("Authorization", "Bearer $it") }
        }

    private suspend fun call(path: String, body: String? = null, timeoutMs: Int = 4000): String = withContext(Dispatchers.IO) {
        val c = open(path, timeoutMs)
        // At home (plain HTTP) every request gets its own connection, closed straight after: the hub has
        // only a few sockets, and idle kept-alive ones would leave none for the screen stream. Over HTTPS
        // the connection is kept, as a new TLS handshake costs the hub about half a second.
        if (c !is HttpsURLConnection) c.setRequestProperty("Connection", "close")
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw HttpException(code, text)
            text
        } finally {
            c.disconnect()
        }
    }

    suspend fun info(timeoutMs: Int = 1500): HubInfo = json.decodeFromString(call("/api/info", timeoutMs = timeoutMs))

    suspend fun pair(code: String): PairResponse =
        json.decodeFromString(call("/api/pair", """{"code":"$code"}"""))

    suspend fun state(): HubState = json.decodeFromString(call("/api/state"))

    suspend fun history(hours: Int): HistoryResponse = json.decodeFromString(call("/api/history?hours=$hours", timeoutMs = 10_000))

    /** IQAir's countries, the states of [country] or the cities of [state]; the hub asks IQAir with its key. */
    suspend fun iqairList(country: String?, state: String?): IqList {
        fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")
        val q = listOfNotNull(country?.let { "country=" + enc(it) }, state?.let { "state=" + enc(it) }).joinToString("&")
        return json.decodeFromString(call("/api/iqair" + (if (q.isEmpty()) "" else "?$q"), timeoutMs = 20_000))
    }

    /** OpenAQ stations near the weather place; the hub asks OpenAQ with its key. */
    suspend fun openaqList(): OaList = json.decodeFromString(call("/api/openaq", timeoutMs = 20_000))

    suspend fun events(since: Long): EventsResponse = json.decodeFromString(call("/api/events?since=$since"))

    suspend fun setOutput(id: String, on: Boolean? = null, color: String? = null): HubState {
        val parts = buildList {
            add("\"id\":\"$id\"")
            on?.let { add("\"on\":$it") }
            color?.let { add("\"color\":\"$it\"") }
        }
        return json.decodeFromString(call("/api/output", parts.joinToString(",", "{", "}")))
    }

    suspend fun setThresholds(t: Thresholds): HubState =
        json.decodeFromString(call("/api/thresholds", json.encodeToString(Thresholds.serializer(), t)))

    /** The Tap button: [taps] taps (1..7), sent once the gesture is over. */
    suspend fun tap(taps: Int) { call("/api/display", """{"tap":$taps}""") }

    /** The Tap button held: "start" when it starts counting as a hold, "repeat" every 0.5 s, "end" when let go. */
    suspend fun hold(kind: String) { call("/api/display", """{"hold":"$kind"}""") }

    /** Changes OLED settings; see POST /api/display in the hub firmware for the fields. */
    suspend fun setDisplay(fields: JsonObject): HubState =
        json.decodeFromString(call("/api/display", fields.toString()))

    suspend fun cameraControl(query: String): JsonObject =
        json.decodeFromString(call("/api/camera/control?$query", timeoutMs = 6000))

    /** The devices for the hub's screen. */
    suspend fun pushGoogleHome(devices: List<HomeDevice>) {
        val items = buildJsonArray {
            devices.take(8).forEach { d ->
                addJsonObject {
                    put("id", d.id); put("name", d.name); put("kind", d.kind.name.lowercase())
                    put("on", d.on == true); put("online", d.online)
                }
            }
        }
        call("/api/ghome", buildJsonObject { put("devices", items) }.toString())
    }

    /** The name the hub shows; "" goes back to the Google Home name. */
    suspend fun setHomeAlias(id: String, name: String) {
        call("/api/ghome", buildJsonObject { putJsonObject("alias") { put("id", id); put("name", name) } }.toString())
    }

    /** Reports a device switch the app ran for the hub's screen. */
    suspend fun commandDone(seq: Long, ok: Boolean) {
        call("/api/ghome", buildJsonObject { put("done", seq); put("ok", ok) }.toString())
    }

    suspend fun snapshot(): Bitmap? = withContext(Dispatchers.IO) {
        val c = open("/api/camera/snapshot", 8000)
        try {
            if (c.responseCode != 200) throw HttpException(c.responseCode, "snapshot")
            c.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            c.disconnect()
        }
    }

    /** One frame of the hub's OLED (works through the cloud relay too). */
    suspend fun oledFrame(): OledFrame? = withContext(Dispatchers.IO) {
        val c = open("/api/oled", 6000)
        try {
            if (c.responseCode != 200) throw HttpException(c.responseCode, "oled")
            OledFrame.parse(c.inputStream.use { it.readBytes() })
        } finally {
            c.disconnect()
        }
    }

    /** The hub's OLED live: a frame each time the panel changes (animations included). Home network only. */
    fun oledStream(): Flow<OledFrame> = flow {
        val c = open("/api/oled/stream", 6000)
        try {
            if (c.responseCode != 200) throw HttpException(c.responseCode, "oled")
            val input = BufferedInputStream(c.inputStream, 4 * OledFrame.LEN)
            val buf = ByteArray(OledFrame.LEN)
            while (true) {
                currentCoroutineContext().ensureActive()
                input.readFully(buf, buf.size)
                OledFrame.parse(buf)?.let { emit(it) } ?: throw IOException("bad oled frame")
            }
        } finally {
            c.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Live camera as a stream of decoded frames. The hub sends MJPEG:
     * "--sentinelframe\r\nContent-Type: image/jpeg\r\nContent-Length: N\r\n\r\n<N bytes>" per frame.
     */
    fun stream(): Flow<Bitmap> = flow {
        val c = open("/api/camera/stream", 10_000)
        try {
            if (c.responseCode != 200) throw HttpException(c.responseCode, "stream")
            val input = BufferedInputStream(c.inputStream, 64 * 1024)
            var buf = ByteArray(64 * 1024)
            // Decode into a ring of three reused bitmaps instead of allocating one per frame (fewer GC
            // pauses while the live view runs). Three, so the frame being shown and the one just
            // handed to the UI are never written while a new frame decodes.
            val ring = arrayOfNulls<Bitmap>(3)
            var slot = 0
            val opts = BitmapFactory.Options().apply { inMutable = true }
            while (true) {
                currentCoroutineContext().ensureActive()
                var length = -1
                while (true) {
                    val line = input.readLine() ?: throw IOException("stream closed")
                    if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
                    else if (line.isEmpty() && length > 0) break
                }
                if (buf.size < length) buf = ByteArray(length)
                input.readFully(buf, length)
                opts.inBitmap = ring[slot]
                val bmp = try {
                    BitmapFactory.decodeByteArray(buf, 0, length, opts)
                } catch (_: IllegalArgumentException) {
                    opts.inBitmap = null  // resolution changed: the old bitmap can't be reused
                    BitmapFactory.decodeByteArray(buf, 0, length, opts)
                }
                if (bmp != null) {
                    ring[slot] = bmp
                    slot = (slot + 1) % ring.size
                    emit(bmp)
                }
            }
        } finally {
            c.disconnect()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private val factories = mutableMapOf<String, SSLSocketFactory>()

        fun sha256(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

        @Synchronized
        fun pinnedFactory(pin: String): SSLSocketFactory = factories.getOrPut(pin) {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = throw java.security.cert.CertificateException()
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                    if (pin.isEmpty() || chain.isEmpty() || !sha256(chain[0]).equals(pin, ignoreCase = true))
                        throw java.security.cert.CertificateException("certificate does not match the paired hub")
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }.socketFactory
        }
    }

    private fun InputStream.readLine(): String? {
        val sb = StringBuilder()
        while (true) {
            val b = read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    private fun InputStream.readFully(dst: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val n = read(dst, off, len - off)
            if (n < 0) throw IOException("stream closed")
            off += n
        }
    }
}
