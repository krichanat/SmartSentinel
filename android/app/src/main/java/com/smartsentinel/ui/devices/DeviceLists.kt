package com.smartsentinel.ui.devices

import com.smartsentinel.ui.components.segmentedItemColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeviceThermostat
import androidx.compose.material.icons.filled.ElectricalServices
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.WbIncandescent
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartsentinel.R
import com.smartsentinel.data.HomeDevice
import com.smartsentinel.data.HubOutput

/** A switchable row; the whole row toggles (M3 Expressive segmented list item with a switch). */
@Composable
fun ToggleRow(
    index: Int,
    count: Int,
    title: String,
    supporting: String?,
    icon: ImageVector,
    checked: Boolean,
    enabled: Boolean = true,
    iconTint: Color? = null,
    onChange: (Boolean) -> Unit,
) {
    SegmentedListItem(
        colors = segmentedItemColors(),
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = { Icon(icon, contentDescription = null, tint = iconTint ?: MaterialTheme.colorScheme.onSurfaceVariant) },
        supportingContent = supporting?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    ) { Text(title) }
}

fun parseColor(hex: String?): Color? = hex?.removePrefix("#")?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

/** The hub's own outputs, plus the camera's light. */
@Composable
fun HubOutputsList(outputs: List<HubOutput>, cameraLight: Boolean?, enabled: Boolean, onToggle: (String, Boolean) -> Unit) {
    val count = outputs.size + if (cameraLight != null) 1 else 0
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        outputs.forEachIndexed { i, o ->
            val name = when {
                o.id == "led" -> stringResource(R.string.out_led)
                o.id.startsWith("out") && o.id.drop(3).toIntOrNull() != null -> stringResource(R.string.out_n, o.id.drop(3).toInt())
                else -> o.name
            }
            val supporting = when {
                o.gpio != null -> stringResource(R.string.out_gpio, o.gpio)
                o.id == "led" -> stringResource(R.string.out_led_desc)
                else -> null
            }
            ToggleRow(
                i, count, name, supporting,
                icon = if (o.id == "led") Icons.Filled.WbIncandescent else Icons.Filled.ElectricalServices,
                checked = o.on,
                enabled = enabled,
                iconTint = if (o.id == "led" && o.on) parseColor(o.color) else null,
            ) { onToggle(o.id, it) }
        }
        if (cameraLight != null) ToggleRow(
            outputs.size, count, stringResource(R.string.out_cam_light), stringResource(R.string.out_cam_light_desc),
            Icons.Filled.FlashlightOn, cameraLight, enabled,
        ) { onToggle("cam_light", it) }
    }
}

fun kindIcon(k: HomeDevice.Kind): ImageVector = when (k) {
    HomeDevice.Kind.LIGHT -> Icons.Filled.Lightbulb
    HomeDevice.Kind.PLUG -> Icons.Filled.Power
    HomeDevice.Kind.SWITCH -> Icons.Filled.ToggleOn
    HomeDevice.Kind.SENSOR -> Icons.Filled.Sensors
    HomeDevice.Kind.THERMOSTAT -> Icons.Filled.DeviceThermostat
    HomeDevice.Kind.OTHER -> Icons.Filled.ToggleOn
}

@Composable
fun HomeDevicesList(devices: List<HomeDevice>, onToggle: (String, Boolean) -> Unit) {
    Column {
        devices.forEachIndexed { i, d ->
            val supporting = listOfNotNull(d.room, if (!d.online) stringResource(R.string.gh_offline) else null).joinToString(" · ").ifEmpty { null }
            ToggleRow(i, devices.size, d.name, supporting, kindIcon(d.kind), d.on == true, enabled = d.online && d.on != null) { onToggle(d.id, it) }
        }
    }
}
