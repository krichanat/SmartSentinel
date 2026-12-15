package com.smartsentinel.ui.home

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.Air
import com.smartsentinel.data.Camera
import com.smartsentinel.data.HistoryResponse
import com.smartsentinel.data.HubState
import com.smartsentinel.data.Link
import com.smartsentinel.data.Thresholds
import com.smartsentinel.data.Weather
import com.smartsentinel.ghome.GoogleHomeBridge
import com.smartsentinel.ui.AlertsRoute
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.SettingsRoute
import com.smartsentinel.ui.alertLabel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.LinkChip
import com.smartsentinel.ui.components.containerTransform
import com.smartsentinel.ui.devices.HomeDevicesList
import com.smartsentinel.ui.devices.HubOutputsList
import com.smartsentinel.ui.ghome.GoogleHomeConnect
import com.smartsentinel.ui.history.CardHeader
import com.smartsentinel.ui.history.HourlyRow
import com.smartsentinel.ui.history.Metric
import com.smartsentinel.ui.history.StatusLine
import com.smartsentinel.ui.history.buckets
import com.smartsentinel.ui.history.hourChange
import com.smartsentinel.ui.history.statusText
import com.smartsentinel.ui.history.tabular
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Home, laid out after Google's Pixel Weather (M3 Expressive), the closest Google app to "readings of
 * one place", following the M3 guidelines it is built on:
 *  1. the room temperature as the one large focal point, on the background rather than in a card
 *     (M3 cards: "Don't force content into cards when spacing, headlines, or dividers would create a
 *     simpler visual hierarchy"; spacing: give the most important content generous space);
 *  2. a warning card in the error container, only while something is wrong;
 *  3. a one-sentence insight (Pixel Weather's "Weather insight");
 *  4. the last 24 hours as a row of values (its hourly card), opening on "Now";
 *  5. humidity and PM2.5 as two tiles side by side (its detail tiles);
 *  6. the camera as a large media card (Google Home's camera card), the app's one container transform;
 *  7. devices, with Google Home's own devices and the connect button.
 * Cards use surface bright on the surface-container background so they read as raised in both themes.
 * The connection state is the chip under the temperature (tappable), so the app bar has no subtitle here.
 * Feed layout: one column on phones (cards fill the width, 16dp margins), more columns from about 720dp.
 * Every item has a key and a content type so the grid can reuse and skip items.
 */
@Composable
fun HomeScreen(vm: SentinelViewModel, nav: Nav) {
    val link by vm.link.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val day by vm.day.collectAsStateWithLifecycle()
    val bridge by vm.home.collectAsStateWithLifecycle()
    val homeDevices by bridge.devices.collectAsStateWithLifecycle()
    val homeStatus by bridge.status.collectAsStateWithLifecycle()
    val hasState = state != null
    LaunchedEffect(hasState) {
        while (hasState) { vm.refreshDay(); delay(5 * 60_000L) }  // the hub stores a point every 5 minutes
    }

    AppScaffold(title = stringResource(R.string.app_name)) { padding ->
        val st = state
        if (st == null) {
            NoHub(link, padding, onPair = nav::pair, onDemo = { vm.setDemo(true) })
            return@AppScaffold
        }
        val online = link is Link.Online || link is Link.Demo
        val dir = LocalLayoutDirection.current
        val hours = remember(day) { day?.buckets(Metric.TEMP.col, daily = false)?.takeLast(24) }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(360.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "hero", contentType = "hero", span = { GridItemSpan(maxLineSpan) }) {
                Hero(st.sensor.temperature, st.sensor.humidity, st.thresholds, st.weather, link, onLink = { nav.tab(SettingsRoute) })
            }
            if (st.alerts.isNotEmpty()) item(key = "alerts", contentType = "alerts", span = { GridItemSpan(maxLineSpan) }) {
                AlertCard(st.alerts) { nav.tab(AlertsRoute) }
            }
            val change = day?.hourChange(Metric.TEMP.col)
            if (change != null) item(key = "insight", contentType = "card") { InsightCard(change) }
            if (!hours.isNullOrEmpty()) item(key = "hourly", contentType = "card") {
                ReadingCard(Icons.Filled.Schedule, stringResource(R.string.card_hourly), onClick = { nav.history(Metric.TEMP.key) }) {
                    HourlyRow(Metric.TEMP, hours, Metric.TEMP.normalRange(st))
                }
            }
            item(key = "tiles", contentType = "tiles") {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MetricTile(Metric.HUM, st.sensor.humidity, st.thresholds, null, Modifier.weight(1f).fillMaxHeight()) { nav.history(Metric.HUM.key) }
                    MetricTile(Metric.PM, st.air?.pm25, st.thresholds, st.air, Modifier.weight(1f).fillMaxHeight()) { nav.history(Metric.PM.key) }
                }
            }
            item(key = "camera", contentType = "camera") { CameraCard(vm, st.camera, onOpen = nav::camera) }
            item(key = "devices", contentType = "devices") {
                ReadingCard(Icons.Filled.ToggleOn, stringResource(R.string.card_devices)) {
                    Column(Modifier.padding(horizontal = 0.dp)) {
                        HubOutputsList(st.outputs, null, online) { id, on -> vm.setOutput(id, on) }
                        if (homeStatus == GoogleHomeBridge.Status.READY) {
                            if (homeDevices.isNotEmpty()) HomeDevicesList(homeDevices.take(4)) { id, on -> vm.setHomeDevice(id, on) }
                        } else {
                            Text(
                                stringResource(R.string.gh_not_set_up_body), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                            GoogleHomeConnect(homeStatus, vm::connectHome, Modifier.padding(horizontal = 16.dp))
                        }
                        TextButton(onClick = nav::devices, modifier = Modifier.padding(start = 4.dp, top = 4.dp)) { Text(stringResource(R.string.see_all_devices)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoHub(link: Link, padding: PaddingValues, onPair: () -> Unit, onDemo: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) {
        if (link == Link.Connecting) {
            ContainedLoadingIndicator(Modifier.size(64.dp))
            return@Box
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(400.dp)) {
            Text(
                stringResource(if (link == Link.NotPaired) R.string.welcome_title else R.string.offline_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(if (link == Link.NotPaired) R.string.welcome_body else R.string.offline_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = onPair, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.pair_hub)) }
            if (link == Link.NotPaired) OutlinedButton(onClick = onDemo, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.try_demo)) }
        }
    }
}

/**
 * The top of the screen, left-aligned on the background like Pixel Weather's current conditions: the
 * status with an icon, the room temperature in emphasized display type with tabular figures, humidity
 * and the outdoor temperature in one quiet line, then the connection chip.
 */
@Composable
private fun Hero(temp: Double?, hum: Double?, th: Thresholds, weather: Weather, link: Link, onLink: () -> Unit) {
    val range = th.tempLow..th.tempHigh
    Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 16.dp)) {
        if (temp != null) StatusLine(Metric.TEMP, temp, range, style = MaterialTheme.typography.titleMedium)
        Text(
            temp?.let { Metric.TEMP.format(it) + "°" } ?: "--",
            style = MaterialTheme.typography.displayLargeEmphasized.tabular(),
        )
        val line = listOfNotNull(
            stringResource(R.string.in_room),
            hum?.let { stringResource(R.string.humidity) + " " + Metric.HUM.format(it) + "%" },
            weather.temp?.let { stringResource(R.string.outside_temp, "%.0f".format(it)) },
        ).joinToString(" · ")
        Text(line, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        LinkChip(link, onLink)
    }
}

/** Shown only while the hub reports a problem: the error container makes it stand out (Pixel Weather). */
@Composable
private fun AlertCard(alerts: List<String>, onOpen: () -> Unit) {
    val context = LocalContext.current
    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.card_attention), style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(8.dp))
            alerts.forEach { Text(alertLabel(context, it), style = MaterialTheme.typography.titleMedium) }
        }
    }
}

/** One sentence about the last hour, like Pixel Weather's insight card. */
@Composable
private fun InsightCard(change: Double) {
    val steady = abs(change) < 0.3
    val icon = when { steady -> Icons.AutoMirrored.Filled.TrendingFlat; change > 0 -> Icons.AutoMirrored.Filled.TrendingUp; else -> Icons.AutoMirrored.Filled.TrendingDown }
    val text = when {
        steady -> stringResource(R.string.insight_steady)
        change > 0 -> stringResource(R.string.insight_up, Metric.TEMP.format(change))
        else -> stringResource(R.string.insight_down, Metric.TEMP.format(-change))
    }
    ReadingCard(icon, stringResource(R.string.card_insight)) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

/**
 * Card colour on the surface-container background: surface bright, the surface role that is lighter
 * than the background in both light and dark themes, so cards always read as raised (plain surface
 * is darker than the background in dark theme and made the cards look like holes).
 */
@Composable
private fun cardColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright)

/** Full-width card with a small header, the pattern of Pixel Weather's detail cards. */
@Composable
private fun ReadingCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val body = @Composable {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            CardHeader(icon, title, Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
    if (onClick != null) Card(onClick = onClick, colors = cardColors(), modifier = Modifier.fillMaxWidth()) { body() }
    else Card(colors = cardColors(), modifier = Modifier.fillMaxWidth()) { body() }
}

/** One reading as a half-width tile (Pixel Weather's detail tiles): value, unit, status. Opens its page. */
@Composable
private fun MetricTile(metric: Metric, value: Double?, th: Thresholds, air: Air?, modifier: Modifier, onOpen: () -> Unit) {
    val range = when (metric) { Metric.TEMP -> th.tempLow..th.tempHigh; Metric.HUM -> th.humLow..th.humHigh; Metric.PM -> null }
    Card(onClick = onOpen, colors = cardColors(), modifier = modifier) {
        Column(Modifier.padding(16.dp)) {
            CardHeader(metric.icon, stringResource(metric.title))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value?.let { metric.format(it) } ?: "--", style = MaterialTheme.typography.displaySmallEmphasized.tabular())
                Text(metric.unit, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
            }
            Spacer(Modifier.height(8.dp))
            if (value != null) StatusLine(metric, value, range, statusText(metric, value, range), MaterialTheme.typography.titleSmall)
            else if (metric == Metric.PM) Text(stringResource(R.string.air_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (metric == Metric.PM && air != null) Text(
                stringResource(R.string.pm_source), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Thai Pollution Control Department PM2.5 bands (µg/m³, since 2023): 0-15, 15.1-25, 25.1-37.5, 37.6-75, over 75. */
fun pmLevel(pm: Double): Int = when {
    pm <= 15.0 -> R.string.pm_level_1
    pm <= 25.0 -> R.string.pm_level_2
    pm <= 37.5 -> R.string.pm_level_3
    pm <= 75.0 -> R.string.pm_level_4
    else -> R.string.pm_level_5
}

/**
 * The camera as a large media card, as in Google Home. A still refreshes every 5 s (cheaper than video
 * on the dashboard); tapping it expands the card into the live view with a container transform, the
 * app's single hero transition (M3: reserve container transform for hero moments).
 */
@Composable
private fun CameraCard(vm: SentinelViewModel, cam: Camera, onOpen: () -> Unit) {
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(cam.online) {
        while (cam.online) {
            vm.snapshot()?.let { frame = it }
            delay(5000)
        }
    }
    Card(
        onClick = onOpen,
        colors = cardColors(),
        modifier = Modifier.fillMaxWidth().containerTransform("camera"),
    ) {
        Column(Modifier.padding(vertical = 16.dp)) {
            CardHeader(Icons.Filled.Videocam, stringResource(R.string.card_camera), Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.padding(horizontal = 12.dp).fillMaxWidth().aspectRatio(4f / 3f).clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                val f = frame
                when {
                    !cam.online -> Text(stringResource(R.string.camera_offline), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    f == null -> ContainedLoadingIndicator()
                    else -> Image(f.asImageBitmap(), contentDescription = stringResource(R.string.camera_view), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}
