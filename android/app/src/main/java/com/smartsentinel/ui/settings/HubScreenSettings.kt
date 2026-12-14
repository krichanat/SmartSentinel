package com.smartsentinel.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FrontHand
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.smartsentinel.R
import com.smartsentinel.data.Display
import com.smartsentinel.data.Weather
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.SectionHeader
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private fun pct(b: Int) = (b * 100 + 127) / 255

/**
 * Settings for the hub's OLED: power, sleep timer, ToF wake distance, page timer,
 * and brightness (manual, or automatic from the light sensor through up to 20 calibration points).
 */
@Composable
fun HubScreenSection(vm: SentinelViewModel, d: Display, w: Weather) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var calibrating by rememberSaveable { mutableStateOf(false) }

    SectionHeader(stringResource(R.string.section_screen))
    Column(Modifier.padding(horizontal = 16.dp)) {
        HubToggle(0, 11, Icons.Filled.PowerSettingsNew, stringResource(R.string.screen_power),
            stringResource(if (d.on) R.string.screen_power_on else R.string.screen_power_off), d.on) { vm.display("screen" to it) }
        HubItem(1, 11, Icons.Filled.Timer, stringResource(R.string.screen_sleep),
            if (d.sleepSeconds == 0) stringResource(R.string.screen_never) else stringResource(R.string.screen_after_s, d.sleepSeconds)) { editing = "sleep" }
        HubItem(2, 11, Icons.Filled.Sensors, stringResource(R.string.screen_wake),
            if (d.tof) stringResource(R.string.screen_wake_desc, d.wakeMm / 10f) else stringResource(R.string.screen_wake_no_tof)) { editing = "wake" }
        HubItem(3, 11, Icons.Filled.Schedule, stringResource(R.string.tof_hours),
            if (!d.tof) stringResource(R.string.screen_wake_no_tof)
            else if (d.tofFrom == d.tofTo) stringResource(R.string.tof_hours_all)
            else stringResource(R.string.aod_hours_line, hhmm(d.tofFrom), hhmm(d.tofTo)), enabled = d.tof) { editing = "tofHours" }
        HubItem(4, 11, Icons.Filled.FrontHand, stringResource(R.string.screen_hand),
            if (!d.tof) stringResource(R.string.screen_wake_no_tof)
            else if (d.handOffSeconds == 0) stringResource(R.string.screen_hand_off)
            else stringResource(R.string.screen_hand_desc, d.handOffSeconds), enabled = d.tof) { editing = "hand" }
        HubToggle(5, 11, Icons.Filled.Schedule, stringResource(R.string.show_seconds), stringResource(R.string.show_seconds_desc), d.seconds) { vm.display("seconds" to it) }
        HubToggle(6, 11, Icons.Filled.Home, stringResource(R.string.wake_to_main),
            stringResource(if (d.wakeToMain) R.string.wake_to_main_on else R.string.wake_to_main_off), d.wakeToMain) { vm.display("wakeToMain" to it) }
        HubToggle(7, 11, Icons.Filled.TouchApp, stringResource(R.string.screen_tap), stringResource(R.string.screen_tap_desc), d.tap) { vm.display("tap" to it) }
        HubItem(8, 11, Icons.Filled.ViewCarousel, stringResource(R.string.screen_page),
            if (d.pageSeconds == 0) stringResource(R.string.screen_boot_only) else stringResource(R.string.screen_every_s, d.pageSeconds)) { editing = "page" }
        HubItem(9, 11, Icons.Filled.SkipNext, stringResource(R.string.screen_next), stringResource(R.string.screen_next_desc)) { vm.display("next" to true) }
        HubToggle(10, 11, Icons.Filled.Contrast, stringResource(R.string.pixel_shift), stringResource(R.string.pixel_shift_desc), d.pixelShift) { vm.display("pixelShift" to it) }
    }

    WeatherSection(vm, w)

    SectionHeader(stringResource(R.string.section_aod))
    Column(Modifier.padding(horizontal = 16.dp)) {
        val items = listOf(
            Display.AOD_TIME to R.string.aod_time,
            Display.AOD_TEMP to R.string.aod_temp,
            Display.AOD_HUM to R.string.aod_hum,
            Display.AOD_ALERTS to R.string.aod_alerts,
            Display.AOD_STATUS to R.string.aod_status,
        )
        val count = 3 + items.size
        HubToggle(0, count, Icons.Filled.AccessTime, stringResource(R.string.aod), stringResource(R.string.aod_desc), d.aod) { vm.display("aod" to it) }
        HubItem(1, count, Icons.Filled.Schedule, stringResource(R.string.aod_hours),
            if (d.aodFrom == d.aodTo) stringResource(R.string.aod_all_day) else stringResource(R.string.aod_hours_line, hhmm(d.aodFrom), hhmm(d.aodTo)),
            enabled = d.aod) { editing = "aodHours" }
        HubItem(2, count, Icons.Filled.Timer, stringResource(R.string.aod_off_after),
            if (d.aodSeconds == 0) stringResource(R.string.aod_stays) else stringResource(R.string.screen_after_s, d.aodSeconds),
            enabled = d.aod) { editing = "aodSeconds" }
        items.forEachIndexed { j, (bit, label) ->
            val i = j + 2
            val on = d.aodItems and bit != 0
            SegmentedListItem(
                checked = on,
                onCheckedChange = { vm.display("aodItems" to (if (it) d.aodItems or bit else d.aodItems and bit.inv())) },
                enabled = d.aod,
                shapes = ListItemDefaults.segmentedShapes(i + 1, count),
                modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                trailingContent = { Checkbox(checked = on, onCheckedChange = null, enabled = d.aod) },
            ) { Text(stringResource(label)) }
        }
    }

    SectionHeader(stringResource(R.string.section_brightness))
    Column(Modifier.padding(horizontal = 16.dp)) {
        HubToggle(0, 2, Icons.Filled.BrightnessAuto, stringResource(R.string.auto_brightness),
            if (d.cal.isEmpty()) stringResource(R.string.auto_brightness_uncal)
            else pluralStringResource(R.plurals.auto_brightness_points, d.cal.size, d.cal.size), d.autoBrightness) { vm.display("autoBrightness" to it) }
        HubItem(1, 2, Icons.Filled.Tune, stringResource(R.string.calibrate), stringResource(R.string.calibrate_desc, d.light)) { calibrating = true }
    }
    if (!d.autoBrightness || d.cal.isEmpty()) {
        var manual by remember(d.brightness) { mutableFloatStateOf(d.brightness.toFloat()) }
        Text(
            stringResource(R.string.manual_brightness, pct(manual.roundToInt())),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        )
        Slider(
            value = manual,
            onValueChange = { manual = it },
            onValueChangeFinished = { vm.display("brightness" to manual.roundToInt()) },
            valueRange = 1f..255f,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }

    when (editing) {
        "sleep" -> NumberDialog(stringResource(R.string.screen_sleep), stringResource(R.string.screen_sleep_hint), d.sleepSeconds, 0..3600,
            stringResource(R.string.unit_s), { editing = null }) { vm.display("sleepSeconds" to it); editing = null }
        "hand" -> NumberDialog(stringResource(R.string.screen_hand), stringResource(R.string.screen_hand_hint), d.handOffSeconds, 0..30,
            stringResource(R.string.unit_s), { editing = null }) { vm.display("handOffSeconds" to it); editing = null }
        "wake" -> NumberDialog(stringResource(R.string.screen_wake), stringResource(R.string.screen_wake_hint), d.wakeMm / 10, 2..100,
            stringResource(R.string.unit_cm), { editing = null }) { vm.display("wakeMm" to it * 10); editing = null }
        "aodSeconds" -> NumberDialog(stringResource(R.string.aod_off_after), stringResource(R.string.aod_off_after_hint), d.aodSeconds, 0..3600,
            stringResource(R.string.unit_s), { editing = null }) { vm.display("aodSeconds" to it); editing = null }
        "tofHours" -> HoursDialog(d.tofFrom, d.tofTo, R.string.tof_from, R.string.tof_to, R.string.tof_hours_hint, R.string.tof_hours_all,
            { editing = null }) { from, to -> vm.display("tofFrom" to from, "tofTo" to to); editing = null }
        "aodHours" -> HoursDialog(d.aodFrom, d.aodTo, R.string.aod_from, R.string.aod_to, R.string.aod_hours_hint, R.string.aod_all_day, { editing = null }) { from, to -> vm.display("aodFrom" to from, "aodTo" to to); editing = null }
        "page" -> NumberDialog(stringResource(R.string.screen_page), stringResource(R.string.screen_interval_desc), d.pageSeconds, 0..300,
            stringResource(R.string.unit_s), { editing = null }) { vm.display("pageSeconds" to it); editing = null }
    }
    if (calibrating) CalibrationSheet(vm, d) { calibrating = false }
}

private fun hhmm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

@Composable
internal fun HubItem(index: Int, count: Int, icon: ImageVector, title: String, supporting: String, enabled: Boolean = true, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        enabled = enabled,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = { Icon(icon, contentDescription = null) },
        supportingContent = { Text(supporting) },
    ) { Text(title) }
}

@Composable
internal fun HubToggle(index: Int, count: Int, icon: ImageVector, title: String, supporting: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SegmentedListItem(
        checked = checked,
        onCheckedChange = onChange,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = { Icon(icon, contentDescription = null) },
        supportingContent = { Text(supporting) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    ) { Text(title) }
}

/** A range of hours (AOD, distance-sensor wake): two Material time pickers (start, end); the same time for both means all day. */
@Composable
private fun HoursDialog(from: Int, to: Int, fromTitle: Int, toTitle: Int, hint: Int, allDay: Int, onDismiss: () -> Unit, onSave: (Int, Int) -> Unit) {
    var step by rememberSaveable { mutableStateOf(0) }
    var start by rememberSaveable { mutableStateOf(from) }
    val init = if (step == 0) from else to
    val picker = rememberTimePickerState(initialHour = init / 60, initialMinute = init % 60, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (step == 0) fromTitle else toTitle)) },
        text = {
            Column {
                Text(stringResource(hint))
                androidx.compose.runtime.key(step) { TimePicker(state = picker, modifier = Modifier.padding(top = 16.dp)) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val m = picker.hour * 60 + picker.minute
                if (step == 0) { start = m; step = 1 } else onSave(start, m)
            }) { Text(stringResource(if (step == 0) R.string.next else R.string.save)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave(0, 0) }) { Text(stringResource(allDay)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** A whole number in [range], typed exactly (to the second or centimetre). */
@Composable
private fun NumberDialog(title: String, hint: String, initial: Int, range: IntRange, unit: String, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial.toString()) }
    val value = text.toIntOrNull()
    val valid = value != null && value in range
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(hint)
                OutlinedTextField(
                    value = text,
                    onValueChange = { t -> text = t.filter { it.isDigit() }.take(4) },
                    singleLine = true,
                    isError = !valid,
                    suffix = { Text(unit) },
                    supportingText = { Text(stringResource(R.string.range_hint, range.first, range.last, unit)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { value?.let(onSave) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Brightness calibration: the hub shows the slider's brightness live; "Save point" stores it against
 * the light level right now. Between saved points the hub draws straight lines.
 */
@Composable
private fun CalibrationSheet(vm: SentinelViewModel, d: Display, onDismiss: () -> Unit) {
    var b by remember { mutableFloatStateOf(d.current.coerceIn(1, 255).toFloat()) }
    var touched by remember { mutableStateOf(false) }
    // Live preview on the hub, a moment after the slider stops moving.
    LaunchedEffect(b, touched) {
        if (!touched) return@LaunchedEffect
        delay(150)
        vm.display("preview" to b.roundToInt())
    }
    ModalBottomSheet(onDismissRequest = { vm.display("preview" to -1); onDismiss() }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.calibrate), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.calibrate_steps),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(stringResource(R.string.light_now), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 24.dp))
            Text(d.light.toString(), style = MaterialTheme.typography.displaySmall)
            Text(stringResource(R.string.manual_brightness, pct(b.roundToInt())), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp))
            Slider(value = b, onValueChange = { b = it; touched = true }, valueRange = 1f..255f)
            Button(
                onClick = { vm.display("calAdd" to b.roundToInt()) },
                enabled = d.cal.size < 20 || d.cal.any { kotlin.math.abs(it.light - d.light) <= 40 },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) { Text(stringResource(R.string.save_point)) }

            Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.saved_points, d.cal.size), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp))
                if (d.cal.isNotEmpty()) TextButton(onClick = { vm.display("calClear" to true) }) { Text(stringResource(R.string.clear_all)) }
            }
            if (d.cal.isEmpty()) {
                Text(stringResource(R.string.no_points), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            }
            d.cal.forEachIndexed { i, p ->
                ListItem(
                    headlineContent = { Text(stringResource(R.string.point_line, p.light, pct(p.b))) },
                    trailingContent = {
                        IconButton(onClick = { vm.display("calDelete" to i) }) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete_point))
                        }
                    },
                )
            }
            Text("", Modifier.padding(bottom = 16.dp))
        }
    }
}
