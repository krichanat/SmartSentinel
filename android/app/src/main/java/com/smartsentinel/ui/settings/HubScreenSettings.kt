package com.smartsentinel.ui.settings

import com.smartsentinel.ui.components.segmentedItemColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.unit.dp
import com.smartsentinel.R
import com.smartsentinel.data.Display
import com.smartsentinel.data.Weather
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.SectionHeader
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal fun pct(b: Int) = (b * 100 + 127) / 255

internal fun hhmm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

@Composable
internal fun HubItem(index: Int, count: Int, icon: ImageVector?, title: String, supporting: String, enabled: Boolean = true, onClick: () -> Unit) {
    SegmentedListItem(
        colors = segmentedItemColors(),
        onClick = onClick,
        enabled = enabled,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = icon?.let { { Icon(it, contentDescription = null) } },
        supportingContent = { Text(supporting) },
    ) { Text(title) }
}

@Composable
internal fun HubToggle(index: Int, count: Int, icon: ImageVector?, title: String, supporting: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SegmentedListItem(
        colors = segmentedItemColors(),
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = icon?.let { { Icon(it, contentDescription = null) } },
        supportingContent = { Text(supporting) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    ) { Text(title) }
}

/** A range of hours (AOD, distance-sensor wake): two Material time pickers (start, end); the same time for both means all day. */
@Composable
internal fun HoursDialog(from: Int, to: Int, fromTitle: Int, toTitle: Int, hint: Int, allDay: Int, onDismiss: () -> Unit, onSave: (Int, Int) -> Unit) {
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

/**
 * Brightness calibration: the hub shows the slider's brightness live; "Save point" stores it against
 * the light level right now. Between saved points the hub draws straight lines.
 */
@Composable
internal fun CalibrationSheet(vm: SentinelViewModel, d: Display, onDismiss: () -> Unit) {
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
