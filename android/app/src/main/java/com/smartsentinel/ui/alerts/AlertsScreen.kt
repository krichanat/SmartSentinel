package com.smartsentinel.ui.alerts

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.HubEvent
import com.smartsentinel.data.Link
import com.smartsentinel.data.Thresholds
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.SectionHeader
import com.smartsentinel.ui.components.linkText
import com.smartsentinel.ui.eventBody
import com.smartsentinel.ui.eventTitle
import kotlin.math.roundToInt

/** Alert limits (checked by the hub itself, so they work with the phone off) and the event history. */
@Composable
fun AlertsScreen(vm: SentinelViewModel) {
    val link by vm.link.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    val dir = LocalLayoutDirection.current

    AppScaffold(title = stringResource(R.string.nav_activity), subtitle = linkText(link)) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(360.dp),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "section1") {
                Column {
                    SectionHeader(stringResource(R.string.limits))
                    val t = state?.thresholds
                    if (t == null) Text(stringResource(R.string.hub_unreachable), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else LimitsEditor(t, link is Link.Online || link is Link.Demo) { vm.setThresholds(it) }
                }
            }
            item(key = "section2") {
                Column {
                    SectionHeader(stringResource(R.string.history))
                    if (events.isEmpty()) Text(stringResource(R.string.no_events), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        events.forEachIndexed { i, e -> EventRow(e, i, events.size) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LimitsEditor(t: Thresholds, enabled: Boolean, onSave: (Thresholds) -> Unit) {
    // Local copies so the sliders move freely; saved to the hub when the drag ends.
    var temp by remember { mutableStateOf(t.tempLow.toFloat()..t.tempHigh.toFloat()) }
    var hum by remember { mutableStateOf(t.humLow.toFloat()..t.humHigh.toFloat()) }
    LaunchedEffect(t) {
        temp = t.tempLow.toFloat()..t.tempHigh.toFloat()
        hum = t.humLow.toFloat()..t.humHigh.toFloat()
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        SegmentedListItem(
            checked = t.enabled,
            onCheckedChange = { onSave(t.copy(enabled = it)) },
            enabled = enabled,
            shapes = ListItemDefaults.segmentedShapes(0, 2),
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            supportingContent = { Text(stringResource(R.string.limits_enabled_desc)) },
            trailingContent = { Switch(checked = t.enabled, onCheckedChange = null, enabled = enabled) },
        ) { Text(stringResource(R.string.limits_enabled)) }
        SegmentedListItem(
            checked = t.light,
            onCheckedChange = { onSave(t.copy(light = it)) },
            enabled = enabled && t.enabled,
            shapes = ListItemDefaults.segmentedShapes(1, 2),
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            supportingContent = { Text(stringResource(R.string.alert_light_desc)) },
            trailingContent = { Switch(checked = t.light, onCheckedChange = null, enabled = enabled && t.enabled) },
        ) { Text(stringResource(R.string.alert_light)) }

        Text(
            stringResource(R.string.temp_range, temp.start.roundToInt(), temp.endInclusive.roundToInt()),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 16.dp),
        )
        RangeSlider(
            value = temp,
            onValueChange = { temp = it },
            onValueChangeFinished = { onSave(t.copy(tempLow = temp.start.roundToInt().toDouble(), tempHigh = temp.endInclusive.roundToInt().toDouble())) },
            valueRange = 0f..50f,
            steps = 49,
            enabled = enabled && t.enabled,
        )
        Text(
            stringResource(R.string.hum_range, hum.start.roundToInt(), hum.endInclusive.roundToInt()),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 8.dp),
        )
        RangeSlider(
            value = hum,
            onValueChange = { hum = it },
            onValueChangeFinished = { onSave(t.copy(humLow = hum.start.roundToInt().toDouble(), humHigh = hum.endInclusive.roundToInt().toDouble())) },
            valueRange = 0f..100f,
            steps = 19,
            enabled = enabled && t.enabled,
        )
        Text(
            stringResource(R.string.limits_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EventRow(e: HubEvent, index: Int, count: Int) {
    val context = LocalContext.current
    val alert = e.active && e.type != "paired"
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = {
            Icon(
                when { e.type == "paired" -> Icons.Filled.Link; alert -> Icons.Filled.Warning; else -> Icons.Filled.CheckCircle },
                contentDescription = null,
                tint = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = { Text(eventBody(context, e.type, e.value)) },
        trailingContent = {
            Text(
                DateUtils.getRelativeTimeSpanString(e.atMillis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                style = MaterialTheme.typography.labelMedium,
            )
        },
    ) { Text(eventTitle(context, e.type, e.active)) }
}
