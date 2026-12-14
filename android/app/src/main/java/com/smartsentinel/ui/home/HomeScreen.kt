package com.smartsentinel.ui.home

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import com.smartsentinel.data.HubState
import com.smartsentinel.data.Link
import com.smartsentinel.ghome.GoogleHomeBridge
import com.smartsentinel.ui.CameraRoute
import com.smartsentinel.ui.DevicesRoute
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.SettingsRoute
import com.smartsentinel.ui.alertLabel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.LinkChip
import com.smartsentinel.ui.components.linkText
import com.smartsentinel.ui.devices.HomeDevicesList
import com.smartsentinel.ui.devices.HubOutputsList
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import com.smartsentinel.data.HistoryResponse
import com.smartsentinel.ui.components.containerTransform
import com.smartsentinel.ui.ghome.GoogleHomeConnect
import com.smartsentinel.ui.history.ChartLine
import com.smartsentinel.ui.history.Metric
import com.smartsentinel.ui.history.MetricChart
import com.smartsentinel.ui.history.series

/**
 * Dashboard, arranged like a Material "operations dashboard": the question "is everything OK?" is
 * answered first by one hero card, then each reading is a card with its value now and a small 24-hour
 * line (a simplified chart). Tapping a reading opens its detail page with a container transform.
 * Cards flow into an adaptive grid (2 readings side by side on a phone, more columns on tablets).
 */
@Composable
fun HomeScreen(vm: SentinelViewModel, nav: Nav) {
    val link by vm.link.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val day by vm.day.collectAsStateWithLifecycle()
    val bridge by vm.home.collectAsStateWithLifecycle()
    val homeDevices by bridge.devices.collectAsStateWithLifecycle()
    val homeStatus by bridge.status.collectAsStateWithLifecycle()
    LaunchedEffect(state != null) {
        while (state != null) { vm.refreshDay(); delay(5 * 60_000L) }  // the hub stores a point every 5 minutes
    }

    AppScaffold(title = stringResource(R.string.app_name), subtitle = linkText(link)) { padding ->
        val st = state
        if (st == null) {
            NoHub(link, padding, onPair = nav::pair, onDemo = { vm.setDemo(true) })
            return@AppScaffold
        }
        val online = link is Link.Online || link is Link.Demo
        val dir = LocalLayoutDirection.current
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { StatusCard(st, link) { nav.tab(SettingsRoute) } }
            item { MetricCard(Metric.TEMP, st, day) { nav.history(Metric.TEMP.key) } }
            item { MetricCard(Metric.HUM, st, day) { nav.history(Metric.HUM.key) } }
            item(span = { GridItemSpan(maxLineSpan) }) { MetricCard(Metric.PM, st, day) { nav.history(Metric.PM.key) } }
            item(span = { GridItemSpan(maxLineSpan) }) { CameraCard(vm, st, onOpen = { nav.tab(CameraRoute) }) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                DashCard(stringResource(R.string.card_devices), onClick = { nav.tab(DevicesRoute) }) {
                    HubOutputsList(st.outputs, null, online) { id, on -> vm.setOutput(id, on) }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                DashCard(stringResource(R.string.card_google_home), onClick = nav::googleHome) {
                    if (homeStatus == GoogleHomeBridge.Status.READY) {
                        if (homeDevices.isEmpty()) Text(stringResource(R.string.gh_no_devices), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else HomeDevicesList(homeDevices.take(4)) { id, on -> vm.setHomeDevice(id, on) }
                    } else {
                        Text(stringResource(R.string.gh_not_set_up_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        GoogleHomeConnect(homeStatus, vm::connectHome, Modifier.padding(top = 12.dp))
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

@Composable
private fun DashCard(title: String, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val body = @Composable {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    if (onClick != null) Card(onClick = onClick, colors = colors, modifier = Modifier.fillMaxWidth()) { body() }
    else Card(colors = colors, modifier = Modifier.fillMaxWidth()) { body() }
}

/**
 * The one hero moment of the app (M3 Expressive tactics: emphasized type, a shape from the Material
 * shape library, the brightest container): the overall state in a few words.
 */
@Composable
private fun StatusCard(st: HubState, link: Link, onLink: () -> Unit) {
    val context = LocalContext.current
    val alert = st.alerts.isNotEmpty()
    val container = if (alert) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer
    val content = if (alert) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
    Card(colors = CardDefaults.cardColors(containerColor = container, contentColor = content), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(56.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (alert) Icons.Filled.Warning else Icons.Filled.CheckCircle, contentDescription = null,
                    tint = if (alert) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (alert) st.alerts.joinToString(" · ") { alertLabel(context, it) } else stringResource(R.string.all_clear),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                )
                Text(
                    stringResource(if (alert) R.string.status_alert_body else R.string.status_ok_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Row(Modifier.padding(start = 16.dp, bottom = 12.dp)) { LinkChip(link, onLink) }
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
 * One reading: label, value now (emphasized display type), a short status with an icon, and the last
 * 24 hours as a simplified line (no axes; the detail page has the full chart).
 */
@Composable
private fun MetricCard(metric: Metric, st: HubState, day: HistoryResponse?, onOpen: () -> Unit) {
    val value = metric.current(st)
    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth().containerTransform("metric-${metric.key}"),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(metric.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(metric.title), style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value?.let { metric.format(it) } ?: "--", style = MaterialTheme.typography.displayMediumEmphasized)
                Text(metric.unit, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 2.dp, bottom = 8.dp))
            }
            if (value != null) {
                val range = metric.normalRange(st)
                val (ok, text) = when {
                    metric == Metric.PM -> (value <= 37.5) to stringResource(pmLevel(value))
                    range == null -> true to ""
                    value > range.endInclusive -> false to stringResource(R.string.metric_short_high)
                    value < range.start -> false to stringResource(R.string.metric_short_low)
                    else -> true to stringResource(R.string.metric_short_normal)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning, contentDescription = null,
                        tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            } else if (metric == Metric.PM) {
                Text(stringResource(R.string.air_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (metric == Metric.PM && st.weather.temp != null) {
                Text(
                    listOf(stringResource(R.string.outside_temp, "%.0f".format(st.weather.temp)), st.weather.place).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val line = day?.series(metric.col)
            if (line != null && !line.isEmpty) {
                Spacer(Modifier.height(8.dp))
                MetricChart(
                    lines = listOf(ChartLine(line, MaterialTheme.colorScheme.primary, "", emphasized = true)),
                    metric = metric, week = false, compact = true, height = 48.dp,
                    limit = metric.limit,
                )
            }
        }
    }
}

/** Camera thumbnail: a still refreshed every 5 s (cheaper than streaming video on the dashboard). */
@Composable
private fun CameraCard(vm: SentinelViewModel, st: HubState, onOpen: () -> Unit) {
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(st.camera.online) {
        while (st.camera.online) {
            vm.snapshot()?.let { frame = it }
            delay(5000)
        }
    }
    DashCard(stringResource(R.string.card_camera), onClick = onOpen) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(MaterialTheme.shapes.large),
            contentAlignment = Alignment.Center,
        ) {
            val f = frame
            when {
                !st.camera.online -> Text(stringResource(R.string.camera_offline), color = MaterialTheme.colorScheme.onSurfaceVariant)
                f == null -> ContainedLoadingIndicator()
                else -> Image(f.asImageBitmap(), contentDescription = stringResource(R.string.camera_view), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
