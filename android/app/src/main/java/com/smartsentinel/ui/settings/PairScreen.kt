package com.smartsentinel.ui.settings

import com.smartsentinel.ui.components.segmentedItemColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.HubRepository
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.SectionHeader

/**
 * Pairing: pick the hub (found on the network, the hub's own Wi-Fi, or typed), then enter the 6-digit
 * code the OLED shows. The hub answers with a token that every later request carries.
 */
@Composable
fun PairScreen(vm: SentinelViewModel, nav: Nav) {
    val discovered by vm.discovered.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    var host by rememberSaveable { mutableStateOf(s.homeHost.ifEmpty { discovered.firstOrNull() ?: "" }) }
    var code by rememberSaveable { mutableStateOf("") }
    var busy by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    AppScaffold(title = stringResource(R.string.pair_hub), onBack = nav::back) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                Text(
                    stringResource(R.string.pair_intro),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                SectionHeader(stringResource(R.string.pair_step_hub))
                val options = (discovered.map { it to false } + (HubRepository.HUB_WIFI_HOST to true)).distinctBy { it.first }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    options.forEachIndexed { i, (h, isAp) ->
                        SegmentedListItem(
                            colors = segmentedItemColors(),
                            selected = host == h,
                            onClick = { host = h },
                            shapes = ListItemDefaults.segmentedShapes(i, options.size),
                            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                            leadingContent = { Icon(if (isAp) Icons.Filled.Wifi else Icons.Filled.Router, contentDescription = null) },
                            supportingContent = { Text(stringResource(if (isAp) R.string.pair_via_ap else R.string.pair_found)) },
                        ) { Text(h) }
                    }
                    OutlinedTextField(
                        host, { host = it.trim() },
                        label = { Text(stringResource(R.string.hub_address)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
                SectionHeader(stringResource(R.string.pair_step_code))
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.pair_code_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        code, { v -> code = v.filter { it.isDigit() }.take(6) },
                        label = { Text(stringResource(R.string.pair_code)) },
                        singleLine = true,
                        isError = error != null,
                        supportingText = error?.let { e -> { Text(pairError(e)) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        textStyle = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    if (busy) LoadingIndicator(Modifier.size(48.dp).align(Alignment.CenterHorizontally))
                    else Button(
                        onClick = {
                            busy = true
                            error = null
                            vm.pair(host, code) { e ->
                                busy = false
                                if (e == null) nav.back() else error = e
                            }
                        },
                        enabled = host.isNotBlank() && code.length == 6,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.pair)) }
                }
            }
        }
    }
}

@Composable
private fun pairError(key: String): String = stringResource(
    when (key) {
        "wrong_code" -> R.string.err_wrong_code
        "not_pairing" -> R.string.err_not_pairing
        "unreachable" -> R.string.err_unreachable
        "pair_at_home" -> R.string.err_pair_at_home
        else -> R.string.err_generic
    }
)
