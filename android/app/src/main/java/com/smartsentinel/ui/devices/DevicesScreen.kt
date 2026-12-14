package com.smartsentinel.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.Link
import com.smartsentinel.ghome.GoogleHomeBridge
import com.smartsentinel.ui.ghome.GoogleHomeConnect
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.SectionHeader
import com.smartsentinel.ui.components.linkText

/** Swatches for the hub's RGB LED (Material baseline tonal hues). */
private val LED_COLORS = listOf("#FFFFFF", "#FFB347", "#FF5A5F", "#7BD389", "#4FC3F7", "#B39DDB")

/** Everything that can be switched: the hub's outputs and Google Home devices, in two groups. */
@Composable
fun DevicesScreen(vm: SentinelViewModel, nav: Nav) {
    val link by vm.link.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val bridge by vm.home.collectAsStateWithLifecycle()
    val homeDevices by bridge.devices.collectAsStateWithLifecycle()
    val homeStatus by bridge.status.collectAsStateWithLifecycle()
    val online = link is Link.Online || link is Link.Demo
    val dir = LocalLayoutDirection.current

    AppScaffold(title = stringResource(R.string.nav_devices), subtitle = linkText(link), onBack = nav::back) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(360.dp),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "section1") {
                Column {
                    SectionHeader(stringResource(R.string.group_hub))
                    val st = state
                    if (st == null) {
                        Text(stringResource(R.string.hub_unreachable), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            HubOutputsList(st.outputs, if (st.camera.online) st.camera.light ?: false else null, online) { id, on -> vm.setOutput(id, on) }
                        }
                        st.outputs.firstOrNull { it.id == "led" }?.let { led ->
                            SectionHeader(stringResource(R.string.led_color))
                            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LED_COLORS.forEach { hex ->
                                    val selected = led.color.equals(hex, ignoreCase = true)
                                    val c = parseColor(hex) ?: Color.White
                                    FilledIconToggleButton(
                                        checked = selected,
                                        onCheckedChange = { vm.setOutput("led", on = true, color = hex) },
                                        enabled = online,
                                        shapes = IconButtonDefaults.toggleableShapes(),
                                        colors = IconButtonDefaults.filledIconToggleButtonColors(containerColor = c, checkedContainerColor = c, contentColor = Color.Black, checkedContentColor = Color.Black),
                                        modifier = Modifier.size(48.dp).semantics { contentDescription = hex },
                                    ) { if (selected) Icon(Icons.Filled.Check, contentDescription = null) }
                                }
                            }
                        }
                    }
                }
            }
            item(key = "section2") {
                Column {
                    SectionHeader(stringResource(R.string.group_google_home))
                    if (homeStatus == GoogleHomeBridge.Status.READY) {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            if (homeDevices.isEmpty()) Text(stringResource(R.string.gh_no_devices), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else HomeDevicesList(homeDevices) { id, on -> vm.setHomeDevice(id, on) }
                            Text(
                                stringResource(R.string.gh_mirrored),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        // Short names for the hub's small screen; kept on the hub only, Google Home keeps its own.
                        if (homeDevices.isNotEmpty() && state != null) Column(Modifier.padding(horizontal = 16.dp)) {
                            com.smartsentinel.ui.ghome.HubNames(homeDevices.take(8), state?.ghome.orEmpty(), state?.voice?.present != false, vm::setHomeAlias)
                        }
                    } else {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Text(stringResource(R.string.gh_not_set_up_title), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(R.string.gh_not_set_up_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                                GoogleHomeConnect(homeStatus, vm::connectHome, Modifier.padding(top = 16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
