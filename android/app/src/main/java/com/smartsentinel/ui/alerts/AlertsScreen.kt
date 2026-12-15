package com.smartsentinel.ui.alerts

import com.smartsentinel.ui.components.segmentedItemColors
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.smartsentinel.ui.components.linkText
import com.smartsentinel.ui.eventBody
import com.smartsentinel.ui.eventTitle
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Activity: what happened, newest first and grouped by day under "Today", "Yesterday" or the date (the
 * Android notification-history pattern), then the alert limits the hub checks by itself.
 * The history comes first because it is what people open this tab for (Android settings guidelines:
 * "Place frequently used settings at the top"). Each day is one M3 Expressive segmented list group:
 * filled items separated by gaps, no dividers (M3 lists: "Use gaps for contained lists").
 */
@Composable
fun AlertsScreen(vm: SentinelViewModel) {
    val link by vm.link.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val events by vm.events.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val dir = LocalLayoutDirection.current
    val days = remember(events) { events.groupBy { dayStart(it.atMillis) }.toList() }

    AppScaffold(title = stringResource(R.string.nav_activity), subtitle = linkText(link)) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = 24.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            if (events.isEmpty()) {
                item(key = "h-empty") { DayHeaderText(stringResource(R.string.history)) }
                item(key = "empty") {
                    Text(stringResource(R.string.no_events), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            days.forEach { (day, list) ->
                item(key = "d$day", contentType = "header") { DayHeader(context, day) }
                itemsIndexed(list, key = { _, e -> "e${e.atMillis}-${e.type}-${e.active}" }, contentType = { _, _ -> "event" }) { i, e ->
                    EventRow(e, i, list.size)
                }
            }
            item(key = "limits-h", contentType = "header") { DayHeaderText(stringResource(R.string.limits)) }
            item(key = "limits", contentType = "limits") {
                val t = state?.thresholds
                if (t == null) Text(stringResource(R.string.hub_unreachable), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else LimitsEditor(t, link is Link.Online || link is Link.Demo) { vm.setThresholds(it) }
            }
        }
    }
}

/** Midnight (local time) of the day [ms] falls in, the key events are grouped by. */
private fun dayStart(ms: Long): Long = Calendar.getInstance().run {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    timeInMillis
}

@Composable
private fun DayHeader(context: android.content.Context, day: Long) {
    val today = dayStart(System.currentTimeMillis())
    val text = when (day) {
        today -> stringResource(R.string.today)
        dayStart(today - 12 * 3600_000L) -> stringResource(R.string.yesterday)
        else -> DateUtils.formatDateTime(context, day, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY)
    }
    DayHeaderText(text)
}

/** Group heading (M3 list subheader) inside the list's 16dp margin, aligned with the item text. */
@Composable
private fun DayHeaderText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
    )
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
    val on = enabled && t.enabled
    Column {
        SegmentedListItem(
            colors = segmentedItemColors(),
            checked = t.enabled,
            onCheckedChange = { onSave(t.copy(enabled = it)) },
            enabled = enabled,
            shapes = ListItemDefaults.segmentedShapes(0, 4),
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            supportingContent = { Text(stringResource(R.string.limits_enabled_desc)) },
            trailingContent = { Switch(checked = t.enabled, onCheckedChange = null, enabled = enabled) },
        ) { Text(stringResource(R.string.limits_enabled)) }
        SegmentedListItem(
            colors = segmentedItemColors(),
            checked = t.light,
            onCheckedChange = { onSave(t.copy(light = it)) },
            enabled = on,
            shapes = ListItemDefaults.segmentedShapes(1, 4),
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            supportingContent = { Text(stringResource(R.string.alert_light_desc)) },
            trailingContent = { Switch(checked = t.light, onCheckedChange = null, enabled = on) },
        ) { Text(stringResource(R.string.alert_light)) }
        // The ranges depend on the main switch, so they sit under it and are disabled with it.
        SegmentedListItem(
            colors = segmentedItemColors(),
            shapes = ListItemDefaults.segmentedShapes(2, 4),
            enabled = on,
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            supportingContent = {
                RangeSlider(
                    value = temp,
                    onValueChange = { temp = it },
                    onValueChangeFinished = { onSave(t.copy(tempLow = temp.start.roundToInt().toDouble(), tempHigh = temp.endInclusive.roundToInt().toDouble())) },
                    valueRange = 0f..50f,
                    steps = 49,
                    enabled = on,
                )
            },
        ) { Text(stringResource(R.string.temp_range, temp.start.roundToInt(), temp.endInclusive.roundToInt())) }
        SegmentedListItem(
            colors = segmentedItemColors(),
            shapes = ListItemDefaults.segmentedShapes(3, 4),
            enabled = on,
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            supportingContent = {
                RangeSlider(
                    value = hum,
                    onValueChange = { hum = it },
                    onValueChangeFinished = { onSave(t.copy(humLow = hum.start.roundToInt().toDouble(), humHigh = hum.endInclusive.roundToInt().toDouble())) },
                    valueRange = 0f..100f,
                    steps = 19,
                    enabled = on,
                )
            },
        ) { Text(stringResource(R.string.hum_range, hum.start.roundToInt(), hum.endInclusive.roundToInt())) }
        // Footer text under the group (AOSP settings guidelines: footer for explanatory content).
        Text(
            stringResource(R.string.limits_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun EventRow(e: HubEvent, index: Int, count: Int) {
    val context = LocalContext.current
    val alert = e.active && e.type != "paired"
    SegmentedListItem(
        colors = segmentedItemColors(),
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = {
            Icon(
                when { e.type == "paired" -> Icons.Filled.Link; alert -> Icons.Filled.Warning; else -> Icons.Filled.CheckCircle },
                contentDescription = null,
                tint = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = eventBody(context, e.type, e.value, e.active).takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        trailingContent = {
            // Trailing text for supplemental details (M3 lists); the day is in the group heading.
            Text(
                android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(e.atMillis)),
                style = MaterialTheme.typography.labelMedium,
            )
        },
    ) { Text(eventTitle(context, e.type, e.active)) }
}
