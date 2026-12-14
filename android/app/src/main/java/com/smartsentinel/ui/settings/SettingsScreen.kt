package com.smartsentinel.ui.settings

import android.app.LocaleManager
import android.os.LocaleList
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.BuildConfig
import com.smartsentinel.R
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.SectionHeader
import com.smartsentinel.ui.components.linkText

@Composable
fun SettingsScreen(vm: SentinelViewModel, nav: Nav) {
    val link by vm.link.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    val dir = LocalLayoutDirection.current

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
                        val mic = st?.voice?.present != false  // no mic on the hub: no Voice row
                        val rows = if (s.paired || s.demo) (if (mic) 5 else 4) else 1
                        val after = if (mic) 1 else 0
                        Row(0, rows, Icons.Filled.QrCode, stringResource(if (s.paired) R.string.pair_again else R.string.pair_hub), stringResource(R.string.pair_hint)) { nav.pair() }
                        if (s.paired || s.demo) {
                            Row(1, rows, Icons.Filled.Tv, stringResource(R.string.section_screen),
                                hubDisplaySummary(st?.display ?: com.smartsentinel.data.Display())) { nav.hubDisplay() }
                            if (mic) Row(2, rows, Icons.Filled.Mic, stringResource(R.string.voice),
                                voiceSummary(st?.voice ?: com.smartsentinel.data.Voice())) { nav.voice() }
                            Row(2 + after, rows, Icons.Filled.Memory, stringResource(R.string.hub_info),
                                if (st == null) "—" else stringResource(R.string.hub_info_line, st.fw, st.wifi.ip.ifEmpty { "—" }, st.wifi.ap)) {}
                            Row(3 + after, rows, Icons.Filled.LinkOff, stringResource(R.string.forget_hub), stringResource(R.string.forget_hub_desc)) { confirmForget = true }
                        }
                    }
                    SectionHeader(stringResource(R.string.section_connection))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Row(0, 2, Icons.Filled.Home, stringResource(R.string.home_address), s.homeHost.ifEmpty { stringResource(R.string.auto_discover) }) { editing = "home" }
                        Row(1, 2, Icons.Filled.Cloud, stringResource(R.string.remote_address), s.remoteHost.ifEmpty { stringResource(R.string.remote_address_none) }) { editing = "remote" }
                    }
                    Text(
                        stringResource(R.string.remote_note),
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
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
                    SectionHeader(stringResource(R.string.section_language))
                    LanguagePicker()
                    SectionHeader(stringResource(R.string.section_other))
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Toggle(0, 2, Icons.Filled.Science, stringResource(R.string.demo_mode), stringResource(R.string.demo_mode_desc), s.demo) { vm.setDemo(it) }
                        Row(1, 2, Icons.Filled.Info, stringResource(R.string.about), stringResource(R.string.about_line, BuildConfig.VERSION_NAME)) {}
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
}

@Composable
private fun Row(index: Int, count: Int, icon: ImageVector, title: String, supporting: String, onClick: () -> Unit) {
    SegmentedListItem(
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
        checked = checked,
        onCheckedChange = onChange,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
        leadingContent = { Icon(icon, contentDescription = null) },
        supportingContent = { Text(supporting) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    ) { Text(title) }
}

/** Per-app language (Android 13 LocaleManager): follow the system, English, or Thai. */
@Composable
private fun LanguagePicker() {
    val context = LocalContext.current
    val lm = context.getSystemService(LocaleManager::class.java)
    var current by remember { mutableStateOf(lm.applicationLocales.toLanguageTags()) }
    val options = listOf("" to R.string.lang_system, "en" to R.string.lang_en, "th" to R.string.lang_th)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, (tag, label) ->
            ToggleButton(
                checked = current == tag,
                onCheckedChange = {
                    current = tag
                    lm.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
                },
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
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
