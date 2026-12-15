package com.smartsentinel.ui.camera

import com.smartsentinel.ui.components.segmentedItemColors
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.SupportingPaneScaffold
import androidx.compose.material3.adaptive.layout.SupportingPaneScaffoldRole
import androidx.compose.material3.adaptive.navigation.rememberSupportingPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.Link
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.containerTransform
import com.smartsentinel.ui.components.SectionHeader
import com.smartsentinel.ui.components.linkText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Short labels (frame height) so four connected buttons fit a 360dp-wide phone.
private val RESOLUTIONS = listOf("qvga" to "240p", "vga" to "480p", "svga" to "600p", "hd" to "720p")

/**
 * Live camera. Uses the M3 supporting-pane canonical layout: on wide windows the controls sit in a
 * supporting pane beside the video; on compact windows the pane is hidden and the controls follow the video.
 */
@Composable
fun CameraScreen(vm: SentinelViewModel, nav: com.smartsentinel.ui.Nav) {
    val link by vm.link.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val navigator = rememberSupportingPaneScaffoldNavigator()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var fps by remember { mutableStateOf(0f) }

    // Collect frames for as long as the screen is shown; reconnect after errors.
    LaunchedEffect(Unit) {
        while (true) {
            try {
                var count = 0
                var since = System.nanoTime()
                vm.cameraFrames().collect {
                    frame = it
                    count++
                    val dt = (System.nanoTime() - since) / 1e9f
                    if (dt >= 1f) { fps = count / dt; count = 0; since = System.nanoTime() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            fps = 0f
            delay(2000)
        }
    }

    val cam = state?.camera
    val enabled = (link is Link.Online || link is Link.Demo) && cam?.online == true

    fun saveSnapshot() = scope.launch {
        val bmp = vm.snapshot()
        val ok = bmp != null && withContext(Dispatchers.IO) { saveToGallery(context, bmp) }
        snackbar.showSnackbar(context.getString(if (ok) R.string.snapshot_saved else R.string.snapshot_failed))
    }

    AppScaffold(title = stringResource(R.string.nav_camera), subtitle = linkText(link), snackbar = snackbar, onBack = nav::back, modifier = Modifier.containerTransform("camera")) { padding ->
        val controlsBeside = navigator.scaffoldValue[SupportingPaneScaffoldRole.Supporting] != PaneAdaptedValue.Hidden
        SupportingPaneScaffold(
            directive = navigator.scaffoldDirective,
            value = navigator.scaffoldValue,
            modifier = Modifier.padding(padding),
            mainPane = {
                AnimatedPane {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Video(frame, cam?.online == true, fps, link)
                        Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                            HorizontalFloatingToolbar(expanded = true) {
                                IconButton(onClick = { saveSnapshot() }, enabled = enabled) {
                                    Icon(Icons.Filled.PhotoCamera, contentDescription = stringResource(R.string.take_snapshot))
                                }
                                IconButton(onClick = { vm.setOutput("cam_light", !(cam?.light ?: false)) }, enabled = enabled) {
                                    Icon(
                                        if (cam?.light == true) Icons.Filled.FlashlightOff else Icons.Filled.FlashlightOn,
                                        contentDescription = stringResource(R.string.out_cam_light),
                                    )
                                }
                                IconButton(onClick = { vm.cameraControl("vflip=${1 - (cam?.vflip ?: 0)}") }, enabled = enabled) {
                                    Icon(Icons.Filled.SwapVert, contentDescription = stringResource(R.string.flip_vertical))
                                }
                                IconButton(onClick = { vm.cameraControl("hmirror=${1 - (cam?.hmirror ?: 0)}") }, enabled = enabled) {
                                    Icon(Icons.Filled.Flip, contentDescription = stringResource(R.string.mirror))
                                }
                            }
                        }
                        if (!controlsBeside) Controls(vm, cam, enabled)
                    }
                }
            },
            supportingPane = {
                AnimatedPane {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { Controls(vm, cam, enabled) }
                }
            },
        )
    }
}

@Composable
private fun Video(frame: Bitmap?, online: Boolean, fps: Float, link: Link) {
    Box(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(4f / 3f).clip(MaterialTheme.shapes.extraLarge).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        when {
            frame != null && online -> Image(frame.asImageBitmap(), contentDescription = stringResource(R.string.camera_view), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            online -> ContainedLoadingIndicator()
            else -> Text(
                stringResource(if (link is Link.Online || link is Link.Demo) R.string.camera_offline else R.string.hub_unreachable),
                color = Color.White,
            )
        }
        if (fps > 0f) Text(
            "%.0f fps".format(fps),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
        )
    }
}

@Composable
private fun Controls(vm: SentinelViewModel, cam: com.smartsentinel.data.Camera?, enabled: Boolean) {
    SectionHeader(stringResource(R.string.resolution))
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        RESOLUTIONS.forEachIndexed { i, (key, label) ->
            ToggleButton(
                checked = cam?.res == key,
                onCheckedChange = { if (it) vm.cameraControl("res=$key") },
                enabled = enabled,
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    RESOLUTIONS.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
            ) { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
        }
    }
    SectionHeader(stringResource(R.string.image))
    Column(Modifier.padding(horizontal = 16.dp)) {
        SegmentedListItem(
            colors = segmentedItemColors(),
            checked = cam?.vflip == 1,
            onCheckedChange = { vm.cameraControl("vflip=${if (it) 1 else 0}") },
            enabled = enabled,
            shapes = ListItemDefaults.segmentedShapes(0, 3),
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            trailingContent = { Switch(checked = cam?.vflip == 1, onCheckedChange = null, enabled = enabled) },
        ) { Text(stringResource(R.string.flip_vertical)) }
        SegmentedListItem(
            colors = segmentedItemColors(),
            checked = cam?.hmirror == 1,
            onCheckedChange = { vm.cameraControl("hmirror=${if (it) 1 else 0}") },
            enabled = enabled,
            shapes = ListItemDefaults.segmentedShapes(1, 3),
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            trailingContent = { Switch(checked = cam?.hmirror == 1, onCheckedChange = null, enabled = enabled) },
        ) { Text(stringResource(R.string.mirror)) }
        SegmentedListItem(
            colors = segmentedItemColors(),
            checked = cam?.light == true,
            onCheckedChange = { vm.setOutput("cam_light", it) },
            enabled = enabled,
            shapes = ListItemDefaults.segmentedShapes(2, 3),
            modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
            supportingContent = { Text(stringResource(R.string.out_cam_light_desc)) },
            trailingContent = { Switch(checked = cam?.light == true, onCheckedChange = null, enabled = enabled) },
        ) { Text(stringResource(R.string.out_cam_light)) }
    }
    SectionHeader(stringResource(R.string.camera_info))
    Text(
        stringResource(R.string.camera_info_line, cam?.sensor ?: "—", cam?.res?.uppercase() ?: "—", cam?.quality ?: 0),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp),
    )
}

/** Saves to Pictures/Smart Sentinel through MediaStore (no storage permission needed). */
private fun saveToGallery(context: Context, bmp: Bitmap): Boolean {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "sentinel_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Smart Sentinel")
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    return context.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } ?: false
}
