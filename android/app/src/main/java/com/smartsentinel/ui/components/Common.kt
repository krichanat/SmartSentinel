package com.smartsentinel.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartsentinel.R
import com.smartsentinel.data.Link
import com.smartsentinel.data.Route

/**
 * Screen frame: collapsing large flexible top app bar (M3 Expressive) with the connection state as
 * subtitle, optional back button, snackbar host and window insets. The bottom inset is left to the
 * navigation bar; a navigation rail consumes the start inset before this runs.
 */
/** One snackbar host for the whole app, so failed actions can be reported from any screen. */
val LocalSnackbar = androidx.compose.runtime.staticCompositionLocalOf<SnackbarHostState?> { null }

@Composable
fun AppScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    snackbar: SnackbarHostState? = LocalSnackbar.current,
    content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(title) },
                subtitle = subtitle?.let { { Text(it) } },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = actions,
                // M3 app bars: "initially the same color as the background, then fill with a contrasting
                // color on scroll". The background here is surface container, so one step up on scroll.
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                scrollBehavior = scroll,
            )
        },
        snackbarHost = { snackbar?.let { SnackbarHost(it) } },
        content = content,
    )
}

/** One line describing how the phone reaches the hub, used as the top app bar subtitle. */
@Composable
fun linkText(link: Link): String = when (link) {
    Link.NotPaired -> stringResource(R.string.link_not_paired)
    Link.Connecting -> stringResource(R.string.link_connecting)
    Link.Unauthorized -> stringResource(R.string.link_unauthorized)
    Link.Demo -> stringResource(R.string.link_demo)
    is Link.Offline -> stringResource(R.string.link_offline)
    is Link.Online -> when (link.route) {
        Route.HOME_NETWORK -> stringResource(R.string.link_home)
        Route.HUB_WIFI -> stringResource(R.string.link_hub_wifi)
        Route.REMOTE -> stringResource(R.string.link_remote)
        Route.CLOUD -> stringResource(R.string.link_cloud)
    }
}

/** Assist chip with an icon for the connection state (dashboard header). */
@Composable
fun LinkChip(link: Link, onClick: () -> Unit) {
    val icon = when (link) {
        is Link.Online -> when (link.route) {
            Route.HOME_NETWORK -> Icons.Filled.Home
            Route.HUB_WIFI -> Icons.Filled.Wifi
            Route.REMOTE -> Icons.Filled.Public
            Route.CLOUD -> Icons.Filled.Cloud
        }
        Link.Demo -> Icons.Filled.Science
        Link.Unauthorized -> Icons.Filled.Lock
        Link.NotPaired -> Icons.Filled.Link
        else -> Icons.Filled.CloudOff
    }
    AssistChip(
        onClick = onClick,
        label = { Text(linkText(link)) },
        leadingIcon = { Icon(icon, contentDescription = null, Modifier.padding(0.dp), tint = MaterialTheme.colorScheme.primary) },
        colors = AssistChipDefaults.assistChipColors(),
    )
}

/** Section title above a group of list items (M3 list subheader). */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

/**
 * Segmented list items on the surface-container background: surface bright, lighter than the
 * background in both themes (the default, plain surface, is darker than it in dark theme), matching
 * the cards. A disabled item keeps the container and only its content fades.
 */
@Composable
fun segmentedItemColors() = androidx.compose.material3.ListItemDefaults.segmentedColors(
    containerColor = MaterialTheme.colorScheme.surfaceBright,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceBright,
)
