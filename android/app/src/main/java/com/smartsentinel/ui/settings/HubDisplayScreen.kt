package com.smartsentinel.ui.settings

import com.smartsentinel.ui.components.segmentedItemColors
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.BrightnessLow
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FrontHand
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.smartsentinel.data.OledFrame
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.Display
import com.smartsentinel.data.HubState
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.SectionHeader
import com.smartsentinel.ui.history.tabular
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/*
 * The hub's OLED, laid out after the Android settings guidelines
 * (source.android.com/docs/core/settings/settings-guidelines):
 * - its own screen, linked from Settings, with an illustration (a preview of the OLED) at the top;
 * - a switch at the top that lights the screen now or lets it sleep; every setting stays changeable while
 *   the screen is dark (it only says whether the panel is lit at the moment);
 * - groups with headers, each row's summary showing its current value;
 * - choices in a radio dialog instead of typed numbers, sliders for continuous values;
 * - rarely used settings under "Advanced" (3 or more of them), expanded in place;
 * - a footer under a divider for the explanation.
 */

/** Preset choices, in seconds. 0 means never/off/stays, as the hub reads it. */
private val SLEEP_CHOICES = listOf(15, 30, 60, 120, 300, 600, 0)
private val HAND_CHOICES = listOf(0, 1, 2, 3, 5, 10)
private val PAGE_CHOICES = listOf(0, 4, 8, 15, 30, 60)
private val POWER_CHOICES = (1..10).toList()
private val POWER_TOF_CHOICES = listOf(5, 10, 15, 20, 25, 30, 40, 50)  // cm
private val AOD_OFF_CHOICES = listOf(0, 30, 60, 300, 600, 1800)

@Composable
internal fun duration(s: Int): String =
    if (s >= 60 && s % 60 == 0) stringResource(R.string.dur_min, s / 60) else stringResource(R.string.dur_sec, s)

/** Summary for the row in Settings that opens this screen. */
@Composable
fun hubDisplaySummary(d: Display): String = when {
    d.sleepSeconds == 0 -> stringResource(R.string.display_on_always)
    else -> stringResource(R.string.after_dur, duration(d.sleepSeconds))
}

@Composable
fun HubDisplayScreen(vm: SentinelViewModel, nav: Nav) {
    val state by vm.state.collectAsStateWithLifecycle()
    val st = state ?: HubState()
    val d = st.display
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val dir = LocalLayoutDirection.current

    AppScaffold(title = stringResource(R.string.section_screen), onBack = nav::back) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 32.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "preview") {
                PreviewCard {
                    HubPanel(vm, st, aod = false)
                    Text(pageName(d.page), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TapButtons(vm)
                }
            }
            item(key = "main") { MainSwitch(stringResource(R.string.screen_power), d.on) { vm.display("screen" to it) } }

            item(key = "wake") {
                Column {
                    SectionHeader(stringResource(R.string.group_wake))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        val now = if (d.distance in 0..2000) stringResource(R.string.dist_cm, (d.distance + 5) / 10) else "—"
                        HubItem(0, 3, Icons.Filled.FrontHand, stringResource(R.string.wake_near),
                            if (d.tof) stringResource(R.string.wake_near_line, d.wakeMm / 10, now) else stringResource(R.string.screen_wake_no_tof),
                            enabled = d.tof) { dialog = "wake" }
                        HubItem(1, 3, Icons.Filled.Schedule, stringResource(R.string.tof_hours),
                            if (!d.tof) stringResource(R.string.screen_wake_no_tof)
                            else if (d.tofFrom == d.tofTo) stringResource(R.string.tof_hours_all)
                            else stringResource(R.string.aod_hours_line, hhmm(d.tofFrom), hhmm(d.tofTo)),
                            enabled = d.tof) { dialog = "tofHours" }
                        HubToggle(2, 3, Icons.Filled.TouchApp, stringResource(R.string.screen_tap), stringResource(R.string.screen_tap_short), d.tap) { vm.display("tap" to it) }
                    }
                }
            }
            item(key = "sleep") {
                Column {
                    SectionHeader(stringResource(R.string.group_sleep))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HubItem(0, 2, Icons.Filled.Bedtime, stringResource(R.string.sleep_nobody),
                            if (d.sleepSeconds == 0) stringResource(R.string.screen_never) else stringResource(R.string.after_dur, duration(d.sleepSeconds))) { dialog = "sleep" }
                        HubItem(1, 2, Icons.Filled.FrontHand, stringResource(R.string.screen_hand),
                            if (!d.tof) stringResource(R.string.screen_wake_no_tof)
                            else if (d.handOffSeconds == 0) stringResource(R.string.screen_hand_off)
                            else duration(d.handOffSeconds),
                            enabled = d.tof) { dialog = "hand" }
                    }
                }
            }
            item(key = "brightness") {
                Column {
                    SectionHeader(stringResource(R.string.section_brightness))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        val autoActive = d.autoBrightness && d.cal.isNotEmpty()
                        var manual by remember(d.brightness) { mutableFloatStateOf(d.brightness.toFloat()) }
                        val shown = if (autoActive) d.current else manual.roundToInt()
                        SegmentedListItem(
                            colors = segmentedItemColors(),
                            shapes = ListItemDefaults.segmentedShapes(0, 3),
                            enabled = !autoActive,
                            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                            supportingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.BrightnessLow, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Slider(
                                        value = if (autoActive) d.current.toFloat() else manual,
                                        onValueChange = { manual = it },
                                        onValueChangeFinished = { vm.display("brightness" to manual.roundToInt()) },
                                        valueRange = 1f..255f,
                                        enabled = !autoActive,
                                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                    )
                                    Icon(Icons.Filled.BrightnessHigh, contentDescription = null, modifier = Modifier.size(20.dp))
                                }
                            },
                            trailingContent = { Text("${pct(shown)}%", style = MaterialTheme.typography.labelLarge.tabular()) },
                        ) { Text(stringResource(R.string.brightness)) }
                        HubToggle(1, 3, Icons.Filled.BrightnessAuto, stringResource(R.string.auto_brightness),
                            if (d.cal.isEmpty()) stringResource(R.string.auto_brightness_uncal)
                            else androidx.compose.ui.res.pluralStringResource(R.plurals.auto_brightness_points, d.cal.size, d.cal.size),
                            d.autoBrightness) { vm.display("autoBrightness" to it) }
                        HubItem(2, 3, Icons.Filled.Tune, stringResource(R.string.calibrate), stringResource(R.string.calibrate_desc, d.light)) { dialog = "calibrate" }
                    }
                }
            }
            item(key = "pages") {
                Column {
                    SectionHeader(stringResource(R.string.group_more_pages))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HubItem(0, 2, Icons.Filled.Contrast, stringResource(R.string.aod),
                            if (!d.aod) stringResource(R.string.state_off)
                            else if (d.aodFrom == d.aodTo) stringResource(R.string.aod_all_day)
                            else stringResource(R.string.aod_hours_line, hhmm(d.aodFrom), hhmm(d.aodTo))) { nav.aod() }
                        val w = st.weather
                        HubItem(1, 2, Icons.Filled.Cloud, stringResource(R.string.section_weather),
                            if (!w.on) stringResource(R.string.state_off) else w.place.ifEmpty { stringResource(R.string.weather_auto) }) { nav.weather() }
                    }
                }
            }
            item(key = "power") {
                Column {
                    SectionHeader(stringResource(R.string.power_menu))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HubItem(0, 3, Icons.Filled.PowerSettingsNew, stringResource(R.string.power_open),
                            stringResource(R.string.power_open_desc, duration(d.powerHold))) { dialog = "powerHold" }
                        HubItem(1, 3, Icons.Filled.TouchApp, stringResource(R.string.power_confirm),
                            stringResource(R.string.power_confirm_desc, duration(d.powerConfirm))) { dialog = "powerConfirm" }
                        HubItem(2, 3, Icons.Filled.FrontHand, stringResource(R.string.power_tof),
                            stringResource(R.string.power_tof_desc, (d.powerTofMm + 5) / 10)) { dialog = "powerTof" }
                    }
                }
            }
            item(key = "advanced") {
                Column {
                    SectionHeader(stringResource(R.string.advanced))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        val n = if (advanced) 5 else 1
                        SegmentedListItem(
                            colors = segmentedItemColors(),
                            onClick = { advanced = !advanced },
                            shapes = ListItemDefaults.segmentedShapes(0, n),
                            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                            leadingContent = { Icon(if (advanced) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null) },
                            supportingContent = { if (!advanced) Text(stringResource(R.string.advanced_summary), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                        ) { Text(stringResource(R.string.advanced)) }
                        if (advanced) {
                            HubItem(1, n, null, stringResource(R.string.screen_page),
                                if (d.pageSeconds == 0) stringResource(R.string.screen_boot_only) else stringResource(R.string.every_dur, duration(d.pageSeconds))) { dialog = "page" }
                            HubToggle(2, n, null, stringResource(R.string.show_seconds), stringResource(R.string.show_seconds_desc), d.seconds) { vm.display("seconds" to it) }
                            HubToggle(3, n, null, stringResource(R.string.wake_to_main),
                                stringResource(if (d.wakeToMain) R.string.wake_to_main_on else R.string.wake_to_main_off), d.wakeToMain) { vm.display("wakeToMain" to it) }
                            HubToggle(4, n, null, stringResource(R.string.pixel_shift), stringResource(R.string.pixel_shift_desc), d.pixelShift) { vm.display("pixelShift" to it) }
                        }
                    }
                }
            }
            item(key = "footer") { Footer(stringResource(R.string.display_footer)) }
        }
    }

    when (dialog) {
        "wake" -> WakeSheet(d, onDismiss = { dialog = null }) { vm.display("wakeMm" to it * 10); dialog = null }
        "tofHours" -> HoursDialog(d.tofFrom, d.tofTo, R.string.tof_from, R.string.tof_to, R.string.tof_hours_hint, R.string.tof_hours_all,
            { dialog = null }) { f, t -> vm.display("tofFrom" to f, "tofTo" to t); dialog = null }
        "sleep" -> ChoiceDialog(stringResource(R.string.sleep_nobody), stringResource(R.string.sleep_hint), SLEEP_CHOICES, d.sleepSeconds,
            { if (it == 0) stringResource(R.string.screen_never) else duration(it) }, { dialog = null }) { vm.display("sleepSeconds" to it); dialog = null }
        "hand" -> ChoiceDialog(stringResource(R.string.screen_hand), stringResource(R.string.screen_hand_hint_short), HAND_CHOICES, d.handOffSeconds,
            { if (it == 0) stringResource(R.string.screen_hand_off) else duration(it) }, { dialog = null }) { vm.display("handOffSeconds" to it); dialog = null }
        "page" -> ChoiceDialog(stringResource(R.string.screen_page), stringResource(R.string.page_hint), PAGE_CHOICES, d.pageSeconds,
            { if (it == 0) stringResource(R.string.screen_boot_only) else stringResource(R.string.every_dur, duration(it)) }, { dialog = null }) { vm.display("pageSeconds" to it); dialog = null }
        "calibrate" -> CalibrationSheet(vm, d) { dialog = null }
        "powerHold" -> ChoiceDialog(stringResource(R.string.power_open), stringResource(R.string.power_open_hint), POWER_CHOICES, d.powerHold,
            { duration(it) }, { dialog = null }) { vm.display("powerHold" to it); dialog = null }
        "powerTof" -> ChoiceDialog(stringResource(R.string.power_tof), stringResource(R.string.power_tof_hint), POWER_TOF_CHOICES, (d.powerTofMm + 5) / 10,
            { stringResource(R.string.cm_value, it) }, { dialog = null }) { vm.display("powerTofMm" to it * 10); dialog = null }
        "powerConfirm" -> ChoiceDialog(stringResource(R.string.power_confirm), stringResource(R.string.power_confirm_hint), POWER_CHOICES, d.powerConfirm,
            { duration(it) }, { dialog = null }) { vm.display("powerConfirm" to it); dialog = null }
    }
}

/** The always-on display's own screen: main switch, what it shows, and when. */
@Composable
fun AodScreen(vm: SentinelViewModel, nav: Nav) {
    val state by vm.state.collectAsStateWithLifecycle()
    val st = state ?: HubState()
    val d = st.display
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val dir = LocalLayoutDirection.current
    val items = listOf(
        Display.AOD_TIME to R.string.aod_time,
        Display.AOD_TEMP to R.string.aod_temp,
        Display.AOD_HUM to R.string.aod_hum,
        Display.AOD_ALERTS to R.string.aod_alerts,
        Display.AOD_STATUS to R.string.aod_status,
    )
    AppScaffold(title = stringResource(R.string.aod), onBack = nav::back) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 32.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "preview") { PreviewCard { HubPanel(vm, st, aod = true) } }
            item(key = "main") { MainSwitch(stringResource(R.string.aod_use), d.aod) { vm.display("aod" to it) } }
            item(key = "show") {
                Column {
                    SectionHeader(stringResource(R.string.aod_show))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        items.forEachIndexed { i, (bit, label) ->
                            val on = d.aodItems and bit != 0
                            SegmentedListItem(
                                colors = segmentedItemColors(),
                                checked = on,
                                onCheckedChange = { vm.display("aodItems" to (if (it) d.aodItems or bit else d.aodItems and bit.inv())) },
                                enabled = d.aod,
                                shapes = ListItemDefaults.segmentedShapes(i, items.size),
                                modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                                trailingContent = { androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null, enabled = d.aod) },
                            ) { Text(stringResource(label)) }
                        }
                    }
                }
            }
            item(key = "when") {
                Column {
                    SectionHeader(stringResource(R.string.aod_when))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HubItem(0, 2, Icons.Filled.Schedule, stringResource(R.string.aod_hours),
                            if (d.aodFrom == d.aodTo) stringResource(R.string.aod_all_day) else stringResource(R.string.aod_hours_line, hhmm(d.aodFrom), hhmm(d.aodTo)),
                            enabled = d.aod) { dialog = "hours" }
                        HubItem(1, 2, Icons.Filled.Bedtime, stringResource(R.string.aod_off_after),
                            if (d.aodSeconds == 0) stringResource(R.string.aod_stays) else stringResource(R.string.after_dur, duration(d.aodSeconds)),
                            enabled = d.aod) { dialog = "off" }
                    }
                }
            }
            item(key = "footer") { Footer(stringResource(R.string.aod_footer)) }
        }
    }
    when (dialog) {
        "hours" -> HoursDialog(d.aodFrom, d.aodTo, R.string.aod_from, R.string.aod_to, R.string.aod_hours_hint, R.string.aod_all_day,
            { dialog = null }) { f, t -> vm.display("aodFrom" to f, "aodTo" to t); dialog = null }
        "off" -> ChoiceDialog(stringResource(R.string.aod_off_after), stringResource(R.string.aod_off_hint_short), AOD_OFF_CHOICES, d.aodSeconds,
            { if (it == 0) stringResource(R.string.aod_stays) else duration(it) }, { dialog = null }) { vm.display("aodSeconds" to it); dialog = null }
    }
}

/** Weather settings for the hub's weather page, on their own screen. */
@Composable
fun HubWeatherScreen(vm: SentinelViewModel, nav: Nav) {
    val state by vm.state.collectAsStateWithLifecycle()
    val dir = LocalLayoutDirection.current
    AppScaffold(title = stringResource(R.string.section_weather), onBack = nav::back) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 32.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "weather") { Column { WeatherSection(vm, state?.weather ?: com.smartsentinel.data.Weather()) } }
            item(key = "air") { Column { AirSection(vm, state?.air, state?.iqair ?: com.smartsentinel.data.IqAir(), state?.openaq ?: com.smartsentinel.data.OpenAq()) } }
        }
    }
}

// ---------- pieces ----------

/**
 * The Tap button: works like a finger on the hub's light sensor. The gesture is timed here with the
 * sensor's own rules (firmware loop(): a press of 40 ms to 0.7 s is a tap, taps under 0.35 s apart count
 * together up to 7, 0.7 s and longer is a hold that repeats every 0.5 s), and only the result goes to the
 * hub, so Wi-Fi delays cannot turn a tap into a hold. A standard M3 Expressive button (medium size), whose
 * shape morphs while pressed.
 */
@Composable
private fun TapButtons(vm: SentinelViewModel) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    LaunchedEffect(source) {
        var taps = 0
        var pressedAt = 0L
        var held = false
        var flush: kotlinx.coroutines.Job? = null
        var holdJob: kotlinx.coroutines.Job? = null
        source.interactions.collect { i ->
            when (i) {
                is androidx.compose.foundation.interaction.PressInteraction.Press -> {
                    flush?.cancel()  // another tap may follow: wait for it
                    pressedAt = System.currentTimeMillis()
                    held = false
                    holdJob = launch {
                        kotlinx.coroutines.delay(700)
                        held = true
                        taps = 0
                        vm.hold(true)
                        while (true) { kotlinx.coroutines.delay(500); vm.hold(false) }
                    }
                }
                is androidx.compose.foundation.interaction.PressInteraction.Release,
                is androidx.compose.foundation.interaction.PressInteraction.Cancel -> {
                    holdJob?.cancel()
                    if (held) vm.holdEnd()
                    val ms = System.currentTimeMillis() - pressedAt
                    if (!held) {  // no 40 ms minimum: that filters sensor noise, a button press is never noise
                        taps++
                        if (taps >= 7) { vm.tap(taps); taps = 0 }
                        else flush = launch { kotlinx.coroutines.delay(350); vm.tap(taps); taps = 0 }
                    }
                }
            }
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {},
            interactionSource = source,
            shapes = androidx.compose.material3.ButtonDefaults.shapesFor(androidx.compose.material3.ButtonDefaults.MediumContainerHeight),
            contentPadding = androidx.compose.material3.ButtonDefaults.contentPaddingFor(androidx.compose.material3.ButtonDefaults.MediumContainerHeight),
            modifier = Modifier.heightIn(androidx.compose.material3.ButtonDefaults.MediumContainerHeight),
        ) {
            Icon(Icons.Filled.TouchApp, contentDescription = null,
                modifier = Modifier.size(androidx.compose.material3.ButtonDefaults.iconSizeFor(androidx.compose.material3.ButtonDefaults.MediumContainerHeight)))
            Spacer(Modifier.size(androidx.compose.material3.ButtonDefaults.iconSpacingFor(androidx.compose.material3.ButtonDefaults.MediumContainerHeight)))
            Text(stringResource(R.string.tap_once), style = androidx.compose.material3.ButtonDefaults.textStyleFor(androidx.compose.material3.ButtonDefaults.MediumContainerHeight))
        }
        Text(stringResource(R.string.tap_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun PreviewCard(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            content()
        }
    }
}

/**
 * Android's main switch: the whole feature on or off, at the top of its screen.
 * A large primary-container row; the whole row toggles.
 */
@Composable
internal fun MainSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Surface(
        color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(horizontal = 24.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}

@Composable
internal fun Footer(text: String) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp)) {
        HorizontalDivider()
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun pageName(page: Int): String = stringResource(
    when (page) { 0 -> R.string.page_main; 1 -> R.string.page_weather; 2 -> R.string.page_air; 3 -> R.string.page_network; else -> R.string.page_ghome }
)

/**
 * A drawing of what the OLED shows, from the hub's state (not a capture of the panel): white on black at
 * the panel's 2:1 shape. The main page is drawn for every page except the weather and network ones.
 */
@Composable
internal fun HubPanel(vm: SentinelViewModel, st: HubState, aod: Boolean) {
    val frames = remember(vm) { vm.oledFrames() }
    val frame by frames.collectAsStateWithLifecycle(initialValue = null)
    val f = frame
    val demo by vm.settings.collectAsStateWithLifecycle()
    when {
        f != null -> OledMirror(f, stringResource(if (aod) R.string.preview_aod_desc else R.string.preview_desc))
        demo.demo -> OledPreview(st, aod)  // demo mode has no panel to copy
        // Connected but no frame yet: the panel dark, never a drawing that could differ from the real one.
        else -> OledMirror(OledFrame.DARK, stringResource(R.string.preview_desc))
    }
}

// A 1.3" SH1106 panel: 128 x 64 pixels in an active area of 29.42 x 14.70 mm.
private const val PANEL_W_MM = 29.42f
private const val PANEL_H_MM = 14.70f

/**
 * The hub's OLED pixel for pixel, at the panel's real size on this phone's screen (from the display's
 * dots per inch). Lit pixels are white; the panel's contrast becomes the brightness, so fades, the
 * always-on dimming and every animation look the way they do on the desk.
 */
@Composable
private fun OledMirror(frame: OledFrame, desc: String) {
    val dm = LocalContext.current.resources.displayMetrics
    val density = LocalDensity.current
    val w = with(density) { (PANEL_W_MM * dm.xdpi / 25.4f).toDp() }
    val h = with(density) { (PANEL_H_MM * dm.ydpi / 25.4f).toDp() }
    val bmp = remember { android.graphics.Bitmap.createBitmap(128, 64, android.graphics.Bitmap.Config.ARGB_8888) }
    val img = remember(bmp) { bmp.asImageBitmap() }
    val px = remember { IntArray(128 * 64) }
    for (y in 0 until 64) for (x in 0 until 128) px[y * 128 + x] = if (frame.lit(x, y)) -1 else 0xFF000000.toInt()
    bmp.setPixels(px, 0, 128, 0, 0, 128, 64)
    // SH1106 contrast 0 is dim but still lit; the panel is dark only when powered down.
    val alpha = if (!frame.power) 0f else 0.35f + 0.65f * frame.level / 255f
    val seq = frame.seq
    Box(
        Modifier.background(Color.Black, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 8.dp)
            .semantics { contentDescription = desc },
    ) {
        Canvas(Modifier.size(w, h)) {
            seq.hashCode()  // redraw on every frame: the bitmap object stays the same
            drawImage(
                img, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                alpha = alpha, filterQuality = FilterQuality.None,
            )
        }
    }
}

@Composable
private fun OledPreview(st: HubState, aod: Boolean) {
    val d = st.display
    val t = st.sensor.temperature?.let { "%.1f".format(it) } ?: "--.-"
    val h = st.sensor.humidity?.let { "%.0f".format(it) } ?: "--"
    val clock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date((st.time ?: (System.currentTimeMillis() / 1000)) * 1000))
    val desc = stringResource(if (aod) R.string.preview_aod_desc else R.string.preview_desc)
    val mono = FontFamily.Monospace
    val dim = if (aod) Color(0xFF9A9A9A) else Color(0xFFF2F2F2)
    Box(
        Modifier.widthIn(max = 320.dp).fillMaxWidth().aspectRatio(2f)
            .background(Color.Black, RoundedCornerShape(12.dp))
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (aod) {
                if (d.aodItems and Display.AOD_TIME != 0) Text(clock, color = dim, fontFamily = mono, fontSize = 36.sp)
                val parts = buildList {
                    if (d.aodItems and Display.AOD_TEMP != 0) add("$t°C")
                    if (d.aodItems and Display.AOD_HUM != 0) add("$h%")
                }
                if (parts.isNotEmpty()) Text(parts.joinToString("  "), color = dim, fontFamily = mono, fontSize = 13.sp)
            } else when (d.page) {
                1 -> {
                    val w = st.weather
                    Text(w.place.ifEmpty { "Weather" }, color = dim, fontFamily = mono, fontSize = 13.sp, maxLines = 1)
                    Text(w.temp?.let { "%.0f°".format(it) } ?: "--°", color = dim, fontFamily = mono, fontSize = 34.sp)
                }
                2 -> {
                    Text("Network", color = dim, fontFamily = mono, fontSize = 13.sp)
                    Text(st.wifi.ip.ifEmpty { "—" }, color = dim, fontFamily = mono, fontSize = 18.sp)
                    Text("sentinel.local", color = dim, fontFamily = mono, fontSize = 13.sp)
                }
                else -> {
                    Text(clock, color = dim, fontFamily = mono, fontSize = 40.sp)
                    Text("$t°C   $h%", color = dim, fontFamily = mono, fontSize = 15.sp)
                }
            }
        }
    }
}

/** Android's radio selection dialog: a tap picks and closes. A value set elsewhere is listed too. */
@Composable
internal fun ChoiceDialog(title: String, hint: String, choices: List<Int>, current: Int, label: @Composable (Int) -> String, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val all = if (current in choices) choices else (choices.filter { it != 0 } + current).sorted().let { l -> if (0 in choices) (if (choices.first() == 0) listOf(0) + l else l + 0) else l }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(hint, style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider(Modifier.padding(top = 16.dp))
                // Scrolls when the choices do not fit (the dialog's height is limited); weight keeps the
                // dividers and the hint in view.
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).selectableGroup().padding(vertical = 4.dp)) {
                    all.forEach { v ->
                        Row(
                            Modifier.fillMaxWidth().height(48.dp).selectable(selected = v == current, role = Role.RadioButton) { onPick(v) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = v == current, onClick = null)
                            Text(label(v), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
                        }
                    }
                }
                HorizontalDivider()
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Wake distance in a bottom sheet, with the distance sensor's live reading beside the setting so a hand
 * held out shows where the screen will turn on.
 */
@Composable
private fun WakeSheet(d: Display, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var cm by rememberSaveable { mutableFloatStateOf((d.wakeMm / 10).coerceIn(2, 100).toFloat()) }
    val nowCm = if (d.distance in 0..2000) (d.distance + 5) / 10 else null
    val primary = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val marker = MaterialTheme.colorScheme.tertiary
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column {
                Text(stringResource(R.string.wake_near), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.wake_sheet_body), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(stringResource(R.string.distance_now), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text(nowCm?.let { stringResource(R.string.dist_cm, it) } ?: "—", style = MaterialTheme.typography.headlineMedium.tabular())
                    }
                    val desc = stringResource(R.string.wake_bar_desc, cm.roundToInt(), nowCm?.toString() ?: "—")
                    Canvas(Modifier.fillMaxWidth().height(28.dp).semantics { contentDescription = desc }) {
                        val y = size.height / 2 - 4.dp.toPx()
                        val r = CornerRadius(4.dp.toPx())
                        drawRoundRect(track, Offset(0f, y), Size(size.width, 8.dp.toPx()), r)
                        drawRoundRect(primary, Offset(0f, y), Size(size.width * cm / 100f, 8.dp.toPx()), r)
                        nowCm?.let {
                            val x = size.width * it.coerceAtMost(100) / 100f
                            drawRoundRect(marker, Offset(x - 2.dp.toPx(), 0f), Size(4.dp.toPx(), size.height), CornerRadius(2.dp.toPx()))
                        }
                    }
                    Row { Text("0", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)); Text(stringResource(R.string.dist_cm, 100), style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Legend(primary, stringResource(R.string.legend_range))
                        Legend(marker, stringResource(R.string.legend_now))
                    }
                }
            }
            Column {
                Row {
                    Text(stringResource(R.string.wake_when), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.dist_cm, cm.roundToInt()), style = MaterialTheme.typography.titleMedium.tabular(), color = primary)
                }
                Slider(value = cm, onValueChange = { cm = it }, valueRange = 2f..100f)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { scope.launch { sheet.hide() }.invokeOnCompletion { onDismiss() } }) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.size(8.dp))
                Button(onClick = { onSave(cm.roundToInt()) }) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
private fun Legend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).background(color, RoundedCornerShape(5.dp)))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
