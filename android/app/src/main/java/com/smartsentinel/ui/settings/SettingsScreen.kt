package com.smartsentinel.ui.settings

import com.smartsentinel.ui.components.segmentedItemColors
import android.app.LocaleManager
import android.os.LocaleList
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.BuildConfig
import com.smartsentinel.R
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.SectionHeader
import com.smartsentinel.ui.components.linkText
import com.smartsentinel.ui.theme.Palette
import com.smartsentinel.ui.theme.paletteScheme

/**
 * Settings, following Android's settings pattern (developer.android.com/design/ui/mobile/guides/patterns/settings
 * and source.android.com settings guidelines): small groups under headings, most-used groups first,
 * each row a title plus a summary that shows its current state, switches for on/off, single choices
 * as radio buttons in a dialog, and a dependent setting placed under the one it depends on with a short
 * reason when it is unavailable. Groups are M3 Expressive segmented lists (filled items, gaps).
 */
@Composable
fun SettingsScreen(vm: SentinelViewModel, nav: Nav) {
    val link by vm.link.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    var pickColor by rememberSaveable { mutableStateOf(false) }
    var pickLanguage by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val lm = context.getSystemService(LocaleManager::class.java)
    var lang by remember { mutableStateOf(lm.applicationLocales.toLanguageTags()) }
    val dir = LocalLayoutDirection.current
    val palette = Palette.of(s.palette)

    AppScaffold(title = stringResource(R.string.nav_settings), subtitle = linkText(link)) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(360.dp),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(key = "section1") {
                Column {
                    SectionHeader(stringResource(R.string.section_hub))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        val st = state
                        if (s.paired || s.demo) {
                            val rows = 5
                            Row(0, rows, Icons.Filled.Tv, stringResource(R.string.section_screen),
                                hubDisplaySummary(st?.display ?: com.smartsentinel.data.Display())) { nav.hubDisplay() }
                            Row(1, rows, Icons.Filled.Home, stringResource(R.string.card_google_home),
                                stringResource(R.string.gh_settings_desc)) { nav.googleHome() }
                            Row(2, rows, Icons.Filled.Memory, stringResource(R.string.hub_info),
                                if (st == null) "—" else stringResource(R.string.hub_info_line, st.fw, st.wifi.ip.ifEmpty { "—" }, st.wifi.ap)) {}
                            Row(3, rows, Icons.Filled.QrCode, stringResource(if (s.paired) R.string.pair_again else R.string.pair_hub), stringResource(R.string.pair_hint)) { nav.pair() }
                            if (s.paired) Row(4, rows, Icons.Filled.LinkOff, stringResource(R.string.forget_hub), stringResource(R.string.forget_hub_desc)) { confirmForget = true }
                            else Toggle(4, rows, Icons.Filled.Science, stringResource(R.string.demo_mode), stringResource(R.string.demo_mode_desc), s.demo) { vm.setDemo(it) }
                        } else {
                            Row(0, 2, Icons.Filled.QrCode, stringResource(R.string.pair_hub), stringResource(R.string.pair_hint)) { nav.pair() }
                            Toggle(1, 2, Icons.Filled.Science, stringResource(R.string.demo_mode), stringResource(R.string.demo_mode_desc), s.demo) { vm.setDemo(it) }
                        }
                    }
                    SectionHeader(stringResource(R.string.section_connection))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Row(0, 2, Icons.Filled.Home, stringResource(R.string.home_address), s.homeHost.ifEmpty { stringResource(R.string.auto_discover) }) { editing = "home" }
                        Row(1, 2, Icons.Filled.Cloud, stringResource(R.string.remote_address), s.remoteHost.ifEmpty { stringResource(R.string.remote_address_none) }) { editing = "remote" }
                    }
                    Text(
                        stringResource(R.string.remote_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    )
                }
            }
            item(key = "section2") {
                Column {
                    SectionHeader(stringResource(R.string.section_notifications))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Toggle(0, 2, Icons.Filled.NotificationsActive, stringResource(R.string.alerts_toggle), stringResource(R.string.alerts_toggle_desc), s.alerts) { vm.setAlerts(it) }
                        Toggle(1, 2, Icons.Filled.Sync, stringResource(R.string.monitor_toggle), stringResource(R.string.monitor_toggle_desc), s.monitor) { vm.setMonitor(it) }
                    }
                    SectionHeader(stringResource(R.string.section_appearance))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Toggle(0, 3, Icons.Filled.Wallpaper, stringResource(R.string.dynamic_color), stringResource(R.string.dynamic_color_desc), s.dynamicColor) { vm.setDynamicColor(it) }
                        // Depends on the switch above, so it sits under it and says why it is unavailable.
                        SegmentedListItem(
                            colors = segmentedItemColors(),
                            onClick = { pickColor = true },
                            enabled = !s.dynamicColor,
                            shapes = ListItemDefaults.segmentedShapes(1, 3),
                            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                            leadingContent = { Icon(Icons.Filled.Palette, contentDescription = null) },
                            supportingContent = { Text(if (s.dynamicColor) stringResource(R.string.palette_locked) else stringResource(palette.label)) },
                            trailingContent = { if (!s.dynamicColor) Swatch(palette) },
                        ) { Text(stringResource(R.string.palette)) }
                        Row(2, 3, Icons.Filled.Language, stringResource(R.string.section_language), stringResource(languageLabel(lang))) { pickLanguage = true }
                    }
                    SectionHeader(stringResource(R.string.section_about))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Row(0, 1, Icons.Filled.Info, stringResource(R.string.about), stringResource(R.string.about_line, BuildConfig.VERSION_NAME)) {}
                    }
                }
            }
        }
    }

    editing?.let { which ->
        AddressDialog(
            title = stringResource(if (which == "home") R.string.home_address else R.string.remote_address),
            hint = stringResource(if (which == "home") R.string.home_address_hint else R.string.remote_address_hint),
            initial = if (which == "home") s.homeHost else s.remoteHost,
            onDismiss = { editing = null },
            onSave = { if (which == "home") vm.setHomeHost(it) else vm.setRemoteHost(it); editing = null },
        )
    }
    if (confirmForget) AlertDialog(
        onDismissRequest = { confirmForget = false },
        title = { Text(stringResource(R.string.forget_hub)) },
        text = { Text(stringResource(R.string.forget_hub_confirm)) },
        confirmButton = { TextButton(onClick = { confirmForget = false; vm.forget() }) { Text(stringResource(R.string.forget)) } },
        dismissButton = { TextButton(onClick = { confirmForget = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (pickColor) ChoiceDialog(
        title = stringResource(R.string.palette),
        options = Palette.entries,
        selected = palette,
        label = { stringResource(it.label) },
        leading = { Swatch(it) },
        onDismiss = { pickColor = false },
        onPick = { vm.setPalette(it.key); pickColor = false },
    )
    if (pickLanguage) ChoiceDialog(
        title = stringResource(R.string.section_language),
        options = listOf("", "en", "th"),
        selected = lang,
        label = { stringResource(languageLabel(it)) },
        onDismiss = { pickLanguage = false },
        onPick = {
            lang = it
            pickLanguage = false
            lm.applicationLocales = if (it.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(it)
        },
    )
}

/** Per-app language (Android 13 LocaleManager): follow the system, English or Thai. */
private fun languageLabel(tag: String) = when (tag) { "en" -> R.string.lang_en; "th" -> R.string.lang_th; else -> R.string.lang_system }

/** A palette's colour as a small circle: its primary colour in the current light or dark mode. */
@Composable
private fun Swatch(p: Palette) {
    val dark = isSystemInDarkTheme()
    val color = remember(p, dark) { paletteScheme(p, dark).primary }
    Box(Modifier.size(32.dp).clip(CircleShape).background(color))
}

/**
 * Single choice as radio buttons in a dialog (settings pattern: "Present radio buttons in a dialog or
 * child screen"). Picking an option applies it and closes the dialog, like the system's own pickers.
 */
@Composable
private fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    leading: (@Composable (T) -> Unit)? = null,
    onDismiss: () -> Unit,
    onPick: (T) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.selectableGroup()) {
                items(options.size) { i ->
                    val o = options[i]
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .selectable(selected = o == selected, onClick = { onPick(o) }, role = Role.RadioButton),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = o == selected, onClick = null)
                        Spacer(Modifier.width(16.dp))
                        Text(label(o), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        leading?.invoke(o)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Row(index: Int, count: Int, icon: ImageVector, title: String, supporting: String, onClick: () -> Unit) {
    SegmentedListItem(
        colors = segmentedItemColors(),
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = { Icon(icon, contentDescription = null) },
        supportingContent = { Text(supporting) },
    ) { Text(title) }
}

@Composable
private fun Toggle(index: Int, count: Int, icon: ImageVector, title: String, supporting: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SegmentedListItem(
        colors = segmentedItemColors(),
        checked = checked,
        onCheckedChange = onChange,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = { Icon(icon, contentDescription = null) },
        supportingContent = { Text(supporting) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    ) { Text(title) }
}

@Composable
private fun AddressDialog(title: String, hint: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(hint)
                OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 16.dp), placeholder = { Text("192.168.1.50") })
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
