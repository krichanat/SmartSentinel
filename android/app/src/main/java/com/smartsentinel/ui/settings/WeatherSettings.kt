package com.smartsentinel.ui.settings

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartsentinel.R
import com.smartsentinel.data.Weather
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.SectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Name of a WMO weather code (what Open-Meteo returns). */
fun weatherName(code: Int): Int = when (code) {
    0, 1 -> R.string.wx_clear
    2 -> R.string.wx_partly
    3 -> R.string.wx_cloudy
    45, 48 -> R.string.wx_fog
    in 51..57 -> R.string.wx_drizzle
    in 61..67 -> R.string.wx_rain
    in 71..77, 85, 86 -> R.string.wx_snow
    in 80..82 -> R.string.wx_showers
    in 95..99 -> R.string.wx_storm
    else -> R.string.wx_unknown
}

/**
 * Weather on the hub's main page: on/off and the place. The place is found automatically from the
 * home's internet address, or picked here with Open-Meteo's place search; the hub fetches the weather itself.
 */
@Composable
fun WeatherSection(vm: SentinelViewModel, w: Weather) {
    var picking by rememberSaveable { mutableStateOf(false) }
    SectionHeader(stringResource(R.string.section_weather))
    Column(Modifier.padding(horizontal = 16.dp)) {
        HubToggle(0, 2, Icons.Filled.Cloud, stringResource(R.string.weather),
            if (w.temp != null) stringResource(R.string.weather_now, "%.0f".format(w.temp), stringResource(weatherName(w.code)))
            else stringResource(R.string.weather_desc), w.on) { vm.display("weather" to it) }
        HubItem(1, 2, if (w.auto) Icons.Filled.MyLocation else Icons.Filled.LocationOn, stringResource(R.string.weather_location),
            when {
                w.auto && w.place.isNotEmpty() -> stringResource(R.string.weather_auto_line, w.place)
                w.auto -> stringResource(R.string.weather_auto)
                else -> w.place
            } + "\n" + stringResource(R.string.location_desc), enabled = w.on) { picking = true }
    }
    if (picking) PlaceDialog(
        onDismiss = { picking = false },
        onAuto = { vm.display("wxAuto" to true); picking = false },
    ) { p -> vm.display("wxLat" to p.latitude, "wxLon" to p.longitude, "wxPlace" to p.name); picking = false }
}

/**
 * Outdoor air on the hub (the US AQI in the main page header and on its own page): from IQAir (the
 * AirVisual app's data) when the user saves their own free API key here, else from Open-Meteo. The key
 * goes to the hub only; the hub never sends it back, it only says whether one is set. With a key, the
 * user can pick the IQAir city to read; the free plan has city data only (stations need a paid plan).
 * OpenAQ (also free) gives one station's own PM2.5, so with its key the hub reads that station first.
 */
@Composable
fun AirSection(vm: SentinelViewModel, air: com.smartsentinel.data.Air?, iq: com.smartsentinel.data.IqAir, oa: com.smartsentinel.data.OpenAq) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }  // "iqair" or "openaq": the key dialog
    var pickingCity by rememberSaveable { mutableStateOf(false) }
    var pickingStation by rememberSaveable { mutableStateOf(false) }
    @Composable fun keyLine(has: Boolean, error: String?, none: Int) = when {
        !has -> stringResource(none)
        error == "bad_key" -> stringResource(R.string.iqair_bad_key)
        error == "limit" -> stringResource(R.string.iqair_limit)
        error == "no_station" -> stringResource(R.string.openaq_no_station)
        error == "stale" -> stringResource(R.string.openaq_stale)
        error != null -> stringResource(R.string.iqair_error, error)
        else -> stringResource(R.string.iqair_key_set)
    }
    SectionHeader(stringResource(R.string.air_section))
    Column(Modifier.padding(horizontal = 16.dp)) {
        HubItem(0, 5, Icons.Filled.Air, stringResource(R.string.air_now),
            if (air == null) stringResource(R.string.air_no_reading)
            else stringResource(R.string.air_now_line, air.aqi, "%.0f".format(air.pm25), when (air.source) {
                "iqair" -> "IQAir" + (if (air.city.isNotEmpty()) " · ${air.city}" else "")
                "openaq" -> "OpenAQ" + (if (air.city.isNotEmpty()) " · ${air.city}" else "") + (if (air.provider.isNotEmpty()) " (${air.provider})" else "")
                else -> "Open-Meteo"
            })) {}
        HubItem(1, 5, Icons.Filled.Key, stringResource(R.string.openaq_key), keyLine(oa.key, oa.error, R.string.openaq_key_none) + "\n" + stringResource(R.string.openaq_key_desc)) { editing = "openaq" }
        HubItem(2, 5, Icons.Filled.Sensors, stringResource(R.string.openaq_station),
            when {
                !oa.key -> stringResource(R.string.openaq_needs_key)
                oa.sensor == 0L -> stringResource(R.string.openaq_nearest)
                else -> oa.name
            }, enabled = oa.key) { pickingStation = true }
        HubItem(3, 5, Icons.Filled.Key, stringResource(R.string.iqair_key), keyLine(iq.key, iq.error, R.string.iqair_key_none)) { editing = "iqair" }
        HubItem(4, 5, Icons.Filled.Place, stringResource(R.string.iqair_city),
            when {
                !iq.key -> stringResource(R.string.iqair_city_needs_key)
                iq.city.isEmpty() -> stringResource(R.string.iqair_city_nearest)
                else -> listOf(iq.city, iq.state, iq.country).joinToString(", ")
            } + "\n" + stringResource(R.string.iqair_city_desc), enabled = iq.key) { pickingCity = true }
    }
    when (editing) {
        "iqair" -> KeyDialog(stringResource(R.string.iqair_key), stringResource(R.string.iqair_key_help), iq.key,
            onDismiss = { editing = null }) { k -> vm.display("iqairKey" to k); editing = null }
        "openaq" -> KeyDialog(stringResource(R.string.openaq_key), stringResource(R.string.openaq_key_help), oa.key,
            onDismiss = { editing = null }) { k -> vm.display("openaqKey" to k); editing = null }
    }
    // Opens on the cities of the state IQAir uses now (picked, or the nearest city's), so the filter finds a district at once.
    val startCountry = iq.country.ifEmpty { air?.country.orEmpty() }.ifEmpty { null }
    val startState = (if (iq.city.isNotEmpty()) iq.state else air?.state.orEmpty()).ifEmpty { null }
    if (pickingCity) IqCityDialog(vm, startCountry, if (startCountry != null) startState else null,
        onDismiss = { pickingCity = false },
        onNearest = { vm.display("iqCity" to ""); pickingCity = false },
    ) { country, state, city -> vm.display("iqCountry" to country, "iqState" to state, "iqCity" to city); pickingCity = false }
    if (pickingStation) StationDialog(vm, oa.sensor,
        onDismiss = { pickingStation = false },
        onNearest = { vm.display("oaSensor" to 0); pickingStation = false },
    ) { st -> vm.display("oaSensor" to st.sensor, "oaName" to st.name, "oaProvider" to st.provider); pickingStation = false }
}

/** Paste an API key for the hub ("" from Remove deletes it). The key goes to the hub only. */
@Composable
private fun KeyDialog(title: String, help: String, hasKey: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var key by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(help)
                OutlinedTextField(
                    value = key, onValueChange = { key = it.trim() }, singleLine = true,
                    label = { Text(stringResource(R.string.iqair_key_field)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(enabled = key.length >= 10, onClick = { onSave(key) }) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            Row {
                if (hasKey) TextButton(onClick = { onSave("") }) { Text(stringResource(R.string.iqair_remove)) }
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            }
        },
    )
}

/**
 * OpenAQ stations with PM2.5 within 25 km of the weather place, nearest first, with how far each is and
 * how old its last reading is. The radio marks the one in use; "Use nearest" lets the hub pick.
 */
@Composable
private fun StationDialog(vm: SentinelViewModel, current: Long, onDismiss: () -> Unit, onNearest: () -> Unit, onPick: (com.smartsentinel.data.OaStation) -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    var items by remember { mutableStateOf<List<com.smartsentinel.data.OaStation>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val r = vm.openaqList()
        when {
            r == null -> error = ""
            r.error != null -> error = r.error
            else -> items = r.items.sortedBy { it.dist }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.openaq_pick)) },
        text = {
            Column {
                OutlinedTextField(
                    value = filter, onValueChange = { filter = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    label = { Text(stringResource(R.string.iqair_filter)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                val list = items
                when {
                    error != null -> Text(stringResource(when (error) {
                        "bad_key" -> R.string.iqair_bad_key
                        "limit" -> R.string.iqair_limit
                        "no_place" -> R.string.openaq_no_place
                        else -> R.string.iqair_list_failed
                    }), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                    list == null -> androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
                    else -> {
                        val shown = list.filter { it.name.contains(filter.trim(), ignoreCase = true) || it.provider.contains(filter.trim(), ignoreCase = true) }
                        if (shown.isEmpty()) Text(stringResource(R.string.weather_no_results), Modifier.padding(top = 12.dp))
                        LazyColumn(Modifier.heightIn(max = 360.dp).padding(top = 8.dp)) {
                            items(shown) { st ->
                                ListItem(
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    headlineContent = { Text(st.name) },
                                    supportingContent = {
                                        Text(listOf(
                                            if (st.dist >= 1000) "%.1f km".format(st.dist / 1000.0) else "${st.dist} m",
                                            when {
                                                st.age < 0 -> stringResource(R.string.openaq_age_unknown)
                                                st.age < 3600 -> stringResource(R.string.openaq_age_min, (st.age / 60).toInt())
                                                st.age < 172800 -> stringResource(R.string.openaq_age_hours, (st.age / 3600).toInt())
                                                else -> stringResource(R.string.openaq_age_days, (st.age / 86400).toInt())
                                            },
                                            st.provider,
                                        ).filter { it.isNotEmpty() }.joinToString(" · "))
                                    },
                                    leadingContent = { androidx.compose.material3.RadioButton(selected = st.sensor == current, onClick = null) },
                                    modifier = Modifier.clickable { onPick(st) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onNearest) { Text(stringResource(R.string.iqair_use_nearest)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Where this phone is (coarse, city-level), named by the platform geocoder. Asked once, when the user taps
 * "use this phone's location" at home. Null if there is no fix within 15 s.
 */
@SuppressLint("MissingPermission")
private suspend fun phonePlace(context: Context): Place? {
    val lm = context.getSystemService(LocationManager::class.java)
    val provider = if (lm.hasProvider(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.NETWORK_PROVIDER
    val loc: Location = withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine<Location?> { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            lm.getCurrentLocation(provider, signal, context.mainExecutor) { cont.resume(it) }
        }
    } ?: lm.getLastKnownLocation(provider) ?: return null
    val name = if (!Geocoder.isPresent()) null else withTimeoutOrNull(10_000) {
        suspendCancellableCoroutine<String?> { cont ->
            Geocoder(context, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(list: MutableList<android.location.Address>) {
                    val a = list.firstOrNull()
                    cont.resume(a?.subLocality ?: a?.locality ?: a?.subAdminArea ?: a?.adminArea)
                }
                override fun onError(message: String?) = cont.resume(null)
            })
        }
    }
    return Place(name ?: "%.3f, %.3f".format(Locale.ROOT, loc.latitude, loc.longitude), loc.latitude, loc.longitude)
}

@Serializable
private data class Place(val name: String, val latitude: Double, val longitude: Double, val admin1: String? = null, val country: String? = null)

@Serializable
private data class PlaceResults(val results: List<Place> = emptyList())

private val placeJson = Json { ignoreUnknownKeys = true }

/** Open-Meteo place search (free, no key), in the phone's language. */
private suspend fun searchPlaces(q: String): List<Place> = withContext(Dispatchers.IO) {
    val lang = if (Locale.getDefault().language == "th") "th" else "en"
    val url = "https://geocoding-api.open-meteo.com/v1/search?count=8&language=$lang&name=" + URLEncoder.encode(q, "UTF-8")
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 5000
    c.readTimeout = 5000
    try { placeJson.decodeFromString<PlaceResults>(c.inputStream.bufferedReader().readText()).results } finally { c.disconnect() }
}

@Composable
private fun PlaceDialog(onDismiss: () -> Unit, onAuto: () -> Unit, onPick: (Place) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Place>>(emptyList()) }
    var failed by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    var locateFailed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun locate() {
        locating = true
        locateFailed = false
        scope.launch {
            val p = runCatching { phonePlace(context) }.getOrNull()
            locating = false
            if (p != null) onPick(p) else locateFailed = true
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) locate() else locateFailed = true }
    LaunchedEffect(query) {
        if (query.trim().length < 2) { results = emptyList(); return@LaunchedEffect }
        delay(400)  // wait for typing to pause
        failed = false
        results = runCatching { searchPlaces(query.trim()) }.getOrElse { failed = true; emptyList() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.weather_location)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    label = { Text(stringResource(R.string.weather_search)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                when {
                    failed -> Text(stringResource(R.string.weather_search_failed), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                    query.trim().length >= 2 && results.isEmpty() -> Text(stringResource(R.string.weather_no_results), Modifier.padding(top = 12.dp))
                }
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    headlineContent = { Text(stringResource(R.string.use_phone_location)) },
                    supportingContent = {
                        Text(stringResource(if (locateFailed) R.string.location_failed else R.string.use_phone_location_desc),
                            color = if (locateFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    leadingContent = { Icon(Icons.Filled.MyLocation, null) },
                    trailingContent = { if (locating) androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp)) },
                    modifier = Modifier.padding(top = 8.dp).clickable(enabled = !locating) {
                        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) locate()
                        else permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    },
                )
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    items(results) { p ->
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = { Text(p.name) },
                            supportingContent = { Text(listOfNotNull(p.admin1, p.country).joinToString(", ")) },
                            leadingContent = { Icon(Icons.Filled.LocationOn, null) },
                            modifier = Modifier.clickable { onPick(p) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onAuto) { Text(stringResource(R.string.weather_use_auto)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * IQAir city picker: country, then state, then city, each list fetched by the hub with the user's key
 * (one call of the plan's allowance each). It opens on the current state's cities; Back goes up a level. A filter field narrows long lists. "Nearest" goes back to
 * the nearest city to the weather place.
 */
@Composable
private fun IqCityDialog(vm: SentinelViewModel, startCountry: String?, startState: String?, onDismiss: () -> Unit, onNearest: () -> Unit, onPick: (String, String, String) -> Unit) {
    var country by rememberSaveable { mutableStateOf(startCountry) }
    var state by rememberSaveable { mutableStateOf(startState) }
    var filter by rememberSaveable(country, state) { mutableStateOf("") }
    var items by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(country, state) {
        items = null
        error = null
        val r = vm.iqairList(country, state)
        when {
            r == null -> error = ""
            r.error != null -> error = r.error
            else -> items = r.items
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(when {
                country == null -> R.string.iqair_pick_country
                state == null -> R.string.iqair_pick_state
                else -> R.string.iqair_pick_city
            }))
        },
        text = {
            Column {
                if (country != null) Text(listOfNotNull(state, country).joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp))
                OutlinedTextField(
                    value = filter, onValueChange = { filter = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    label = { Text(stringResource(R.string.iqair_filter)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                val list = items
                when {
                    error != null -> Text(stringResource(when (error) {
                        "bad_key" -> R.string.iqair_bad_key
                        "limit" -> R.string.iqair_limit
                        else -> R.string.iqair_list_failed
                    }), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                    list == null -> androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
                    else -> {
                        val shown = list.filter { it.contains(filter.trim(), ignoreCase = true) }
                        if (shown.isEmpty()) Text(stringResource(R.string.weather_no_results), Modifier.padding(top = 12.dp))
                        LazyColumn(Modifier.heightIn(max = 360.dp).padding(top = 8.dp)) {
                            items(shown) { name ->
                                ListItem(
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    headlineContent = { Text(name) },
                                    modifier = Modifier.clickable {
                                        when {
                                            country == null -> country = name
                                            state == null -> state = name
                                            else -> onPick(country!!, state!!, name)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onNearest) { Text(stringResource(R.string.iqair_use_nearest)) } },
        dismissButton = {
            Row {
                if (country != null) TextButton(onClick = { if (state != null) state = null else country = null }) { Text(stringResource(R.string.back)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
