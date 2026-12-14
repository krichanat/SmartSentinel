package com.smartsentinel.ui.ghome

import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.home.matter.Matter
import com.google.android.gms.home.matter.commissioning.CommissioningRequest
import com.smartsentinel.R
import com.smartsentinel.data.MatterInfo
import com.smartsentinel.ghome.GoogleHomeBridge
import com.smartsentinel.ui.devices.HomeDevicesList
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.LocalSnackbar
import kotlinx.coroutines.launch

/** "3497-011-2332": the 11-digit Matter manual code as Google Home shows it. */
fun matterCodeText(code: String) = if (code.length == 11) "${code.take(4)}-${code.substring(4, 7)}-${code.substring(7)}" else code

/**
 * Adds the hub to Google Home as a Matter device. "Add to Google Home" hands the setup payload to
 * Google Play services' Matter commissioning (the same screens as Google Home's own "Add device"), so no
 * QR scan is needed; the QR code on the hub and the 11-digit code are there for the Google Home app.
 */
@Composable
fun GoogleHomeScreen(vm: SentinelViewModel, nav: Nav) {
    val state by vm.state.collectAsStateWithLifecycle()
    val m = state?.matter ?: MatterInfo()
    val bridge by vm.home.collectAsStateWithLifecycle()
    val homeStatus by bridge.status.collectAsStateWithLifecycle()
    val homeDevices by bridge.devices.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            icon = { Icon(Icons.Filled.LinkOff, contentDescription = null) },
            title = { Text(stringResource(R.string.gh_reset_title)) },
            text = { Text(stringResource(R.string.gh_reset_body)) },
            confirmButton = { TextButton(onClick = { confirmReset = false; vm.display("matterReset" to true) }) { Text(stringResource(R.string.gh_reset_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { }

    fun add() {
        error = null
        val request = CommissioningRequest.builder()
            .setDeviceNameHint("Smart Sentinel")
            .apply { m.payload?.let { setOnboardingPayload(it) } }
            .build()
        Matter.getCommissioningClient(context).commissionDevice(request)
            .addOnSuccessListener { sender -> launcher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { e -> error = e.message ?: e.javaClass.simpleName }
    }

    AppScaffold(title = stringResource(R.string.card_google_home), onBack = nav::back) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Part 1: this app controls the devices already in the user's Google Home (Google Home APIs).
                Text(stringResource(R.string.gh_control_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                if (homeStatus == GoogleHomeBridge.Status.READY) {
                    Text(
                        stringResource(R.string.gh_control_ready, homeDevices.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (homeDevices.isEmpty()) Text(stringResource(R.string.gh_no_devices), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else HomeDevicesList(homeDevices) { id, on -> vm.setHomeDevice(id, on) }
                } else {
                    Text(stringResource(R.string.gh_not_set_up_body), style = MaterialTheme.typography.bodyLarge)
                }
                GoogleHomeConnect(homeStatus, vm::connectHome)

                // Part 2: the hub itself as a Matter device in Google Home.
                Text(stringResource(R.string.gh_matter_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
                Card(
                    colors = if (m.commissioned) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
                    else CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (m.commissioned) Icons.Filled.CheckCircle else Icons.Filled.Home, contentDescription = null, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(
                            stringResource(when { !m.running -> R.string.gh_matter_off; m.commissioned -> R.string.gh_matter_connected; else -> R.string.gh_matter_ready }),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                Text(stringResource(R.string.gh_what), style = MaterialTheme.typography.bodyLarge)
                if (m.running && m.commissioned) {
                    Text(stringResource(R.string.gh_not_listed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = { confirmReset = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.LinkOff, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.gh_reset))
                    }
                }
                if (m.running && !m.commissioned) {
                    Button(onClick = ::add, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Home, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.gh_add))
                    }
                    OutlinedButton(onClick = { vm.display("matterCode" to true) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.QrCode2, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.gh_show_code))
                    }
                    error?.let { Text(stringResource(R.string.gh_failed, it), color = MaterialTheme.colorScheme.error) }
                    m.code?.let { code ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.gh_code), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(matterCodeText(code), style = MaterialTheme.typography.headlineSmall)
                                }
                                val copied = stringResource(R.string.gh_copied)
                                TextButton(onClick = {
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Matter", code)))
                                        snackbar?.showSnackbar(copied)
                                    }
                                }) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.gh_copy))
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.gh_need_hub), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.gh_remove), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The account button for the Google Home APIs: a filled "Connect" button before access is granted,
 * an outlined "Change access" (pick another home or account) after, and a short note when this
 * phone's Google Play services can't run the APIs.
 */
@Composable
fun GoogleHomeConnect(status: GoogleHomeBridge.Status, onConnect: () -> Unit, modifier: Modifier = Modifier) {
    when (status) {
        GoogleHomeBridge.Status.READY -> OutlinedButton(onClick = onConnect, modifier = modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Link, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.gh_change_access))
        }
        GoogleHomeBridge.Status.ERROR -> Text(
            stringResource(R.string.gh_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = modifier,
        )
        else -> Button(onClick = onConnect, modifier = modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Link, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.gh_connect))
        }
    }
}
