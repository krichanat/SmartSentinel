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

/**
 * Dashboard. Cards flow into as many columns as fit (adaptive grid, min 320 dp each), so phones get one
 * column, tablets two or three; the status card always spans the full width.
 */
@Composable
fun HomeScreen(vm: SentinelViewModel, nav: Nav) {
    val link by vm.link.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val bridge by vm.home.collectAsStateWithLifecycle()
    val homeDevices by bridge.devices.collectAsStateWithLifecycle()
    val homeStatus by bridge.status.collectAsStateWithLifecycle()

    AppScaffold(title = stringResource(R.string.app_name), subtitle = linkText(link)) { padding ->
        val st = state
        if (st == null) {
            NoHub(link, padding, onPair = nav::pair, onDemo = { vm.setDemo(true) })
            return@AppScaffold
        }
        val online = link is Link.Online || link is Link.Demo
        val dir = LocalLayoutDirection.current
        LazyVerticalGrid(
            columns = GridCells.Adaptive(320.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { StatusCard(st, link) { nav.tab(SettingsRoute) } }
            item { ClimateCard(st, onHistory = nav::history) }
            item { AirCard(st, onHistory = nav::history) }
            item { CameraCard(vm, st, onOpen = { nav.tab(CameraRoute) }) }
            item {
                DashCard(stringResource(R.string.card_devices), onClick = { nav.tab(DevicesRoute) }) {
                    HubOutputsList(st.outputs, null, online) { id, on -> vm.setOutput(id, on) }
                }
            }
            item {
                DashCard(stringResource(R.string.card_google_home), onClick = nav::googleHome) {
                    val m = st.matter
                    Text(
                        stringResource(R.string.gh_status_line, stringResource(when { !m.running -> R.string.gh_matter_off; m.commissioned -> R.string.gh_matter_connected; else -> R.string.gh_matter_ready })),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (homeStatus == GoogleHomeBridge.Status.READY && homeDevices.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        HomeDevicesList(homeDevices.take(4)) { id, on -> vm.setHomeDevice(id, on) }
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
    Card(
        modifier = Modifier.fillMaxWidth().let { if (onClick != null) it.clip(CardDefaults.shape).clickable(onClick = onClick) else it },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun StatusCard(st: HubState, link: Link, onLink: () -> Unit) {
    val context = LocalContext.current
    val alert = st.alerts.isNotEmpty()
    Card(
        colors = if (alert) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)
        else CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (alert) Icons.Filled.Warning else Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (alert) st.alerts.joinToString(" · ") { alertLabel(context, it) } else stringResource(R.string.all_clear),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.status_line, st.wifi.ssid.ifEmpty { "—" }, if (st.camera.online) stringResource(R.string.on) else stringResource(R.string.off)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Row(Modifier.padding(start = 12.dp, bottom = 8.dp)) { LinkChip(link, onLink) }
    }
}

@Composable
private fun ClimateCard(st: HubState, onHistory: () -> Unit) {
    DashCard(stringResource(R.string.card_climate), onClick = onHistory) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Reading(Icons.Filled.Thermostat, st.sensor.temperature?.let { "%.1f".format(it) } ?: "--", "°C", stringResource(R.string.temperature))
            Reading(Icons.Filled.WaterDrop, st.sensor.humidity?.let { "%.0f".format(it) } ?: "--", "%", stringResource(R.string.humidity))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (st.sensor.ok) stringResource(R.string.thresholds_line, st.thresholds.tempLow, st.thresholds.tempHigh, st.thresholds.humLow, st.thresholds.humHigh)
            else stringResource(R.string.sensor_not_ready),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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

@Composable
private fun AirCard(st: HubState, onHistory: () -> Unit) {
    DashCard(stringResource(R.string.card_air), onClick = onHistory) {
        val a = st.air
        if (a == null) {
            Text(stringResource(R.string.air_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@DashCard
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Reading(Icons.Filled.Air, "%.0f".format(a.pm25), "µg/m³", "PM2.5")
            st.weather.temp?.let { Reading(Icons.Filled.Thermostat, "%.0f".format(it), "°C", stringResource(R.string.history_outside)) }
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(pmLevel(a.pm25)), style = MaterialTheme.typography.titleSmall,
            color = if (a.pm25 > 37.5) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Text(
            listOf(st.weather.place, stringResource(R.string.air_note)).filter { it.isNotEmpty() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Reading(icon: androidx.compose.ui.graphics.vector.ImageVector, value: String, unit: String, label: String) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = MaterialTheme.typography.displayMedium)
            Text(unit, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 2.dp, bottom = 8.dp))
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
