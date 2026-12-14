package com.smartsentinel.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.SettingsVoice
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.HubState
import com.smartsentinel.data.Voice
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.SectionHeader
import com.smartsentinel.ui.history.tabular
import kotlinx.coroutines.delay

/*
 * Voice on the hub, laid out like the hub screen page (Android settings guidelines): the OLED at the top
 * (the wake word animation shows there live), a main switch, grouped rows with their value as summary,
 * choices in radio dialogs, a footer. Collecting voice match samples has its own screen, like the
 * "Teach your voice" step of Voice Match on Android: one task, its progress, and what to do next.
 */

private val SENS_LABELS = listOf(R.string.voice_sens_low, R.string.voice_sens_normal, R.string.voice_sens_high)
private val STRICT_LABELS = listOf(R.string.voice_strict_relaxed, R.string.voice_strict_normal, R.string.voice_strict_strict)
private val BOOSTS = listOf(1, 2, 4, 8)

/** Places in the room to say the wake word from, in this order; the hub counts samples per place. */
private val SPOTS = listOf(
    R.string.spot_close, R.string.spot_front, R.string.spot_middle, R.string.spot_corner_facing,
    R.string.spot_corner_away, R.string.spot_left, R.string.spot_right, R.string.spot_seated,
)

/** Samples to aim for at each place: 300 spread over 8 places. */
private fun spotTarget(v: Voice) = (v.max + SPOTS.size - 1) / SPOTS.size

@Composable
fun voiceSummary(v: Voice): String = when {
    !v.on -> stringResource(R.string.state_off)
    v.match && v.samples >= v.min -> stringResource(R.string.voice_summary_match, v.wordLabel)
    else -> stringResource(R.string.voice_summary_on, v.wordLabel)
}

@Composable
private fun modelLine(v: Voice): String? = when (v.model) {
    "downloading" -> stringResource(R.string.voice_model_downloading, v.wordLabel, v.progress)
    "loading" -> stringResource(R.string.voice_model_loading, v.wordLabel)
    "error" -> stringResource(R.string.voice_model_error)
    else -> null
}

@Composable
fun VoiceScreen(vm: SentinelViewModel, nav: Nav) {
    val state by vm.state.collectAsStateWithLifecycle()
    val st = state ?: HubState()
    val live = remember(vm) { vm.voiceLive() }
    val v by live.collectAsStateWithLifecycle(initialValue = st.voice)
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    val dir = LocalLayoutDirection.current
    val matchReady = v.samples >= v.min
    val mline = modelLine(v)

    AppScaffold(title = stringResource(R.string.voice), onBack = nav::back) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 32.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "preview") {
                PreviewCard {
                    HubPanel(vm, st, aod = false)
                    Text(
                        stringResource(R.string.voice_try, v.wordLabel),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item(key = "main") { MainSwitch(stringResource(R.string.voice_use), v.on) { vm.voice("on" to it) } }
            mline?.let { line ->
                item(key = "model") {
                    Column(Modifier.padding(horizontal = 32.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(line, style = MaterialTheme.typography.bodyMedium,
                            color = if (v.model == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (v.model == "downloading") {
                            val p by animateFloatAsState(v.progress / 100f, ProgressIndicatorDefaults.ProgressAnimationSpec, label = "download")
                            LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            item(key = "word") {
                Column {
                    SectionHeader(stringResource(R.string.voice_group_word))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HubItem(0, 2, Icons.Filled.RecordVoiceOver, stringResource(R.string.voice_word), "“${v.wordLabel}”") { dialog = "word" }
                        HubItem(1, 2, Icons.Filled.Tune, stringResource(R.string.voice_sens), stringResource(SENS_LABELS[v.sens.coerceIn(0, 2)])) { dialog = "sens" }
                    }
                }
            }
            item(key = "commands") {
                Column {
                    SectionHeader(stringResource(R.string.voice_cmd_group))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HubToggle(0, 2, Icons.Filled.SettingsVoice, stringResource(R.string.voice_cmd),
                            when {
                                !v.cmd -> stringResource(R.string.voice_cmd_desc)
                                v.listening -> stringResource(R.string.voice_cmd_listening)
                                v.commands -> stringResource(R.string.voice_cmd_ready, v.wordLabel)
                                v.model == "downloading" -> stringResource(R.string.voice_cmd_downloading, v.progress)
                                v.model == "error" -> stringResource(R.string.voice_model_error)
                                else -> stringResource(R.string.voice_cmd_loading)
                            },
                            v.cmd, enabled = v.on) { vm.voice("cmd" to it) }
                        HubItem(1, 2, Icons.Filled.FormatListBulleted, stringResource(R.string.voice_cmd_list),
                            if (v.phrases.isEmpty()) stringResource(R.string.voice_cmd_list_none)
                            else v.phrases.take(6).joinToString("\n") { "“$it”" } + if (v.phrases.size > 6) "\n" + stringResource(R.string.voice_cmd_more, v.phrases.size - 6) else "",
                            enabled = v.cmd) { nav.googleHome() }
                    }
                }
            }
            item(key = "match") {
                Column {
                    SectionHeader(stringResource(R.string.voice_match))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        HubToggle(0, 4, Icons.Filled.Shield, stringResource(R.string.voice_match_only),
                            if (matchReady) stringResource(R.string.voice_match_only_desc)
                            else stringResource(R.string.voice_match_needs, v.min),
                            v.match && matchReady, enabled = matchReady) { vm.voice("match" to it) }
                        HubItem(1, 4, Icons.Filled.Mic, stringResource(R.string.voice_samples),
                            stringResource(R.string.voice_samples_line, v.samples, v.max)) { nav.voiceEnroll() }
                        HubItem(2, 4, Icons.Filled.Tune, stringResource(R.string.voice_strict), stringResource(STRICT_LABELS[v.strict.coerceIn(0, 2)]),
                            enabled = matchReady) { dialog = "strict" }
                        HubItem(3, 4, Icons.Filled.Delete, stringResource(R.string.voice_clear), stringResource(R.string.voice_clear_desc),
                            enabled = v.samples > 0) { dialog = "clear" }
                    }
                }
            }
            item(key = "mic") {
                Column {
                    SectionHeader(stringResource(R.string.voice_group_mic))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        SegmentedListItem(
                            shapes = ListItemDefaults.segmentedShapes(0, 3),
                            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                            leadingContent = { Icon(Icons.Filled.GraphicEq, contentDescription = null) },
                            supportingContent = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                                    LevelBar(v.level)
                                    Text(
                                        if (!v.mic) stringResource(R.string.voice_mic_none)
                                        else stringResource(R.string.voice_level_line, v.noise),
                                    )
                                    Text(
                                        stringResource(R.string.voice_adc_line, v.raw, v.rawMin, v.rawMax, v.rate),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            },
                        ) { Text(stringResource(R.string.voice_level)) }
                        HubItem(1, 3, Icons.Filled.VolumeUp, stringResource(R.string.voice_boost), "×${v.boost}") { dialog = "boost" }
                        HubItem(2, 3, Icons.Filled.RecordVoiceOver, stringResource(R.string.voice_last), lastLine(v)) {}
                    }
                }
            }
            item(key = "footer") { Footer(stringResource(R.string.voice_footer)) }
        }
    }

    when (dialog) {
        "word" -> ChoiceDialog(stringResource(R.string.voice_word), stringResource(R.string.voice_word_hint), v.words.indices.toList(), v.word,
            { "“${v.words[it]}”" }, { dialog = null }) { vm.voice("word" to it); dialog = null }
        "sens" -> ChoiceDialog(stringResource(R.string.voice_sens), stringResource(R.string.voice_sens_hint), listOf(0, 1, 2), v.sens,
            { stringResource(SENS_LABELS[it]) }, { dialog = null }) { vm.voice("sens" to it); dialog = null }
        "strict" -> ChoiceDialog(stringResource(R.string.voice_strict), stringResource(R.string.voice_strict_hint), listOf(0, 1, 2), v.strict,
            { stringResource(STRICT_LABELS[it]) }, { dialog = null }) { vm.voice("strict" to it); dialog = null }
        "boost" -> ChoiceDialog(stringResource(R.string.voice_boost), stringResource(R.string.voice_boost_hint), BOOSTS, v.boost,
            { "×$it" }, { dialog = null }) { vm.voice("boost" to it); dialog = null }
        "clear" -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.voice_clear_title)) },
            text = { Text(stringResource(R.string.voice_clear_body, v.samples)) },
            confirmButton = { TextButton(onClick = { vm.voice("clear" to true, "match" to false); dialog = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun lastLine(v: Voice): String {
    if (v.last == null) return stringResource(R.string.voice_last_none)
    val time = if (v.lastAt > 0) java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(v.lastAt * 1000)) else "—"
    return when (v.last) {
        "owner" -> stringResource(R.string.voice_last_owner, v.confidence, time)
        "stranger" -> stringResource(R.string.voice_last_stranger, v.confidence, time)
        else -> stringResource(R.string.voice_last_wake, time)
    }
}

/** The microphone level, 0..100, moving with M3's progress animation. */
@Composable
private fun LevelBar(level: Int) {
    val p by animateFloatAsState(level / 100f, ProgressIndicatorDefaults.ProgressAnimationSpec, label = "level")
    val desc = stringResource(R.string.voice_level_desc, level)
    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = desc })
}

/**
 * Collecting voice match samples. The hub keeps a sample each time it hears the wake word while this
 * screen is open; the app says where in the room to stand, eight places, about 38 samples each.
 */
@Composable
fun VoiceEnrollScreen(vm: SentinelViewModel, nav: Nav) {
    val state by vm.state.collectAsStateWithLifecycle()
    val live = remember(vm) { vm.voiceLive() }
    val v by live.collectAsStateWithLifecycle(initialValue = state?.voice ?: Voice())
    val dir = LocalLayoutDirection.current
    val target = spotTarget(v)
    var spot by rememberSaveable { mutableIntStateOf(v.spots.indexOfFirst { it < target }.coerceAtLeast(0)) }

    // Start collecting on the hub while this screen is shown; stop when it goes away.
    DisposableEffect(Unit) {
        vm.voice("enroll" to true, "spot" to spot)
        onDispose { vm.voice("enroll" to false) }
    }
    LaunchedEffect(spot) { vm.voice("spot" to spot) }
    // The hub stops by itself after 5 minutes without a sample; keep it going while the screen is open.
    LaunchedEffect(v.enrolling) { if (!v.enrolling) { delay(1500); vm.voice("enroll" to true, "spot" to spot) } }

    // "Kept" for a moment after each new sample.
    var lastSamples by remember { mutableIntStateOf(-1) }
    var kept by remember { mutableStateOf(false) }
    LaunchedEffect(v.samples) {
        if (lastSamples >= 0 && v.samples > lastSamples) { kept = true; delay(1200); kept = false }
        lastSamples = v.samples
    }
    val full = v.samples >= v.max
    val here = v.spots.getOrElse(spot) { 0 }

    AppScaffold(title = stringResource(R.string.voice_samples), onBack = nav::back) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 32.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "progress") {
                PreviewCard {
                    val p by animateFloatAsState(v.samples / v.max.toFloat(), ProgressIndicatorDefaults.ProgressAnimationSpec, label = "samples")
                    Box(contentAlignment = Alignment.Center) {
                        CircularWavyProgressIndicator(progress = { p }, modifier = Modifier.size(168.dp))
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("${v.samples}", style = MaterialTheme.typography.displayMedium.tabular())
                            Text(stringResource(R.string.voice_of_max, v.max), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        when {
                            full -> stringResource(R.string.voice_enroll_full)
                            kept -> stringResource(R.string.voice_enroll_kept)
                            v.model != "ready" -> modelLine(v) ?: stringResource(R.string.voice_model_loading, v.wordLabel)
                            else -> stringResource(R.string.voice_enroll_say, v.wordLabel)
                        },
                        style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
                    )
                    LevelBar(v.level)
                    Text(stringResource(R.string.voice_enroll_hint), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
            item(key = "place") {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.extraLarge,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Filled.Place, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                            Text(stringResource(R.string.voice_place_n, spot + 1, SPOTS.size), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        Text(stringResource(SPOTS[spot]), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(
                            if (here >= target) stringResource(R.string.voice_place_done, here)
                            else stringResource(R.string.voice_place_count, here, target),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { spot = (spot - 1).coerceAtLeast(0) }, enabled = spot > 0) {
                                Icon(Icons.AutoMirrored.Filled.NavigateBefore, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(stringResource(R.string.voice_place_prev), modifier = Modifier.padding(start = 8.dp))
                            }
                            FilledTonalButton(onClick = { spot = (spot + 1).coerceAtMost(SPOTS.size - 1) }, enabled = spot < SPOTS.size - 1) {
                                Text(stringResource(R.string.voice_place_next), modifier = Modifier.padding(end = 8.dp))
                                Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
            item(key = "placesHeader") { SectionHeader(stringResource(R.string.voice_places)) }
            itemsIndexed(SPOTS, key = { i, _ -> "spot$i" }) { i, label ->
                val n = v.spots.getOrElse(i) { 0 }
                SegmentedListItem(
                    selected = i == spot,
                    onClick = { spot = i },
                    shapes = ListItemDefaults.segmentedShapes(i, SPOTS.size),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = ListItemDefaults.SegmentedGap / 2),
                    leadingContent = {
                        if (n >= target) Icon(Icons.Filled.CheckCircle, contentDescription = stringResource(R.string.voice_place_complete), tint = MaterialTheme.colorScheme.primary)
                        else Icon(Icons.Filled.Place, contentDescription = null)
                    },
                    trailingContent = { Text("$n", style = MaterialTheme.typography.labelLarge.tabular()) },
                ) { Text(stringResource(label)) }
            }
            item(key = "footer") { Footer(stringResource(R.string.voice_enroll_footer)) }
        }
    }
}
