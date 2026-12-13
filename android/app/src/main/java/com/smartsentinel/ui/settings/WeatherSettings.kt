package com.smartsentinel.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
            }, enabled = w.on) { picking = true }
    }
    if (picking) PlaceDialog(
        onDismiss = { picking = false },
        onAuto = { vm.display("wxAuto" to true); picking = false },
    ) { p -> vm.display("wxLat" to p.latitude, "wxLon" to p.longitude, "wxPlace" to p.name); picking = false }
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
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    items(results) { p ->
                        ListItem(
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
