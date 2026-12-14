package com.smartsentinel.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FadeThroughNavigationTransitions
import androidx.compose.material3.HorizontalSharedAxisNavigationTransitions
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.NavBackStackEntry
import androidx.navigation.toRoute
import com.smartsentinel.ui.components.LocalNavAnimatedScope
import com.smartsentinel.ui.components.LocalSharedTransitionScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.NavigationItemIconPosition
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarArrangement
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.window.core.layout.WindowSizeClass
import com.smartsentinel.R
import com.smartsentinel.ui.alerts.AlertsScreen
import com.smartsentinel.ui.camera.CameraScreen
import com.smartsentinel.ui.devices.DevicesScreen
import com.smartsentinel.ui.home.HomeScreen
import com.smartsentinel.ui.settings.PairScreen
import com.smartsentinel.ui.settings.SettingsScreen
import kotlinx.serialization.Serializable
import kotlin.reflect.KClass

@Serializable object HomeRoute
@Serializable object CameraRoute
@Serializable object DevicesRoute
@Serializable object AlertsRoute
@Serializable object SettingsRoute
@Serializable object PairRoute
@Serializable data class HistoryRoute(val metric: String = "temp")
@Serializable object GoogleHomeRoute
@Serializable object HubDisplayRoute
@Serializable object AodRoute
@Serializable object HubWeatherRoute
@Serializable object VoiceRoute
@Serializable object VoiceEnrollRoute

private data class TopLevel(val route: Any, val cls: KClass<*>, val label: Int, val icon: ImageVector, val selectedIcon: ImageVector)

private val topLevels = listOf(
    TopLevel(HomeRoute, HomeRoute::class, R.string.nav_home, Icons.Outlined.Home, Icons.Filled.Home),
    TopLevel(AlertsRoute, AlertsRoute::class, R.string.nav_activity, Icons.Outlined.Notifications, Icons.Filled.Notifications),
    TopLevel(SettingsRoute, SettingsRoute::class, R.string.nav_settings, Icons.Outlined.Settings, Icons.Filled.Settings),
)

/** Navigation actions shared by all screens. */
class Nav(private val c: NavHostController) {
    fun back() { c.popBackStack() }
    fun pair() = c.navigate(PairRoute) { launchSingleTop = true }
    fun history(metric: String = "temp") = c.navigate(HistoryRoute(metric)) { launchSingleTop = true }
    fun camera() = c.navigate(CameraRoute) { launchSingleTop = true }
    fun devices() = c.navigate(DevicesRoute) { launchSingleTop = true }
    fun googleHome() = c.navigate(GoogleHomeRoute) { launchSingleTop = true }
    fun hubDisplay() = c.navigate(HubDisplayRoute) { launchSingleTop = true }
    fun aod() = c.navigate(AodRoute) { launchSingleTop = true }
    fun weather() = c.navigate(HubWeatherRoute) { launchSingleTop = true }
    fun voice() = c.navigate(VoiceRoute) { launchSingleTop = true }
    fun voiceEnroll() = c.navigate(VoiceEnrollRoute) { launchSingleTop = true }
    fun tab(route: Any) = c.navigate(route) {
        popUpTo(c.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * App shell. Window size classes pick the navigation component, as in the M3 adaptive guidance:
 * compact width → short navigation bar at the bottom; medium and wider → navigation rail at the start.
 * A wide but short window (a phone in landscape, under 480dp tall) cannot fit five rail items, so it keeps
 * the short navigation bar with horizontal items (icon beside label), the M3 Expressive medium-width bar.
 */
@Composable
fun SentinelNavHost(vm: SentinelViewModel = viewModel()) {
    val controller = rememberNavController()
    val nav = Nav(controller)
    val entry by controller.currentBackStackEntryAsState()
    val dest = entry?.destination
    val isTopLevel = topLevels.any { dest?.hasRoute(it.cls) == true }
    val sizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val wide = sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
    val useRail = wide && sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(vm) {
        vm.messages.collect { key -> snackbar.showSnackbar(context.getString(actionError(key))) }
    }
    val alertCount = state?.alerts?.size ?: 0

    @Composable
    fun ItemIcon(t: TopLevel, selected: Boolean) {
        val icon = @Composable { Icon(if (selected) t.selectedIcon else t.icon, contentDescription = null) }
        if (t.route == AlertsRoute && alertCount > 0) BadgedBox(badge = { Badge { Text("$alertCount") } }) { icon() } else icon()
    }

    val host = @Composable { modifier: Modifier ->
        // Material 3 transition patterns (m3.material.io/styles/motion/transitions/applying-transitions),
        // using Google's own specs from material3:
        //  - top level (navigation bar / rail): a quick fade, out then in (fade through);
        //  - forward and backward (going deeper and back): the Android default, a short horizontal
        //    shared-axis slide with fade, no bounce ("common transitions should not use bouncy springs");
        //  - container transform only for the one hero moment, the camera card opening the live view
        //    (components/Transitions.kt).
        // With "Remove animations" on, Android sets the animator duration scale to 0 and Compose
        // finishes these at once, as the guidance asks for reduced motion.
        fun AnimatedContentTransitionScope<NavBackStackEntry>.peers() =
            topLevels.any { initialState.destination.hasRoute(it.cls) } && topLevels.any { targetState.destination.hasRoute(it.cls) }
        SharedTransitionLayout(modifier) {
            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                NavHost(
                    controller,
                    startDestination = HomeRoute,
                    enterTransition = { if (peers()) FadeThroughNavigationTransitions.transform().targetContentEnter else HorizontalSharedAxisNavigationTransitions.forwardTransform().targetContentEnter },
                    exitTransition = { if (peers()) FadeThroughNavigationTransitions.transform().initialContentExit else HorizontalSharedAxisNavigationTransitions.forwardTransform().initialContentExit },
                    popEnterTransition = { if (peers()) FadeThroughNavigationTransitions.transform().targetContentEnter else HorizontalSharedAxisNavigationTransitions.backwardTransform().targetContentEnter },
                    popExitTransition = { if (peers()) FadeThroughNavigationTransitions.transform().initialContentExit else HorizontalSharedAxisNavigationTransitions.backwardTransform().initialContentExit },
                ) {
                    composable<HomeRoute> { Dest(this) { HomeScreen(vm, nav) } }
                    composable<CameraRoute> { Dest(this) { CameraScreen(vm, nav) } }
                    composable<DevicesRoute> { Dest(this) { DevicesScreen(vm, nav) } }
                    composable<AlertsRoute> { Dest(this) { AlertsScreen(vm) } }
                    composable<SettingsRoute> { Dest(this) { SettingsScreen(vm, nav) } }
                    composable<PairRoute> { Dest(this) { PairScreen(vm, nav) } }
                    composable<HistoryRoute> { e -> Dest(this) { com.smartsentinel.ui.history.HistoryScreen(vm, nav, e.toRoute<HistoryRoute>().metric) } }
                    composable<GoogleHomeRoute> { Dest(this) { com.smartsentinel.ui.ghome.GoogleHomeScreen(vm, nav) } }
                    composable<HubDisplayRoute> { Dest(this) { com.smartsentinel.ui.settings.HubDisplayScreen(vm, nav) } }
                    composable<AodRoute> { Dest(this) { com.smartsentinel.ui.settings.AodScreen(vm, nav) } }
                    composable<HubWeatherRoute> { Dest(this) { com.smartsentinel.ui.settings.HubWeatherScreen(vm, nav) } }
                    composable<VoiceRoute> { Dest(this) { com.smartsentinel.ui.settings.VoiceScreen(vm, nav) } }
                    composable<VoiceEnrollRoute> { Dest(this) { com.smartsentinel.ui.settings.VoiceEnrollScreen(vm, nav) } }
                }
            }
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(com.smartsentinel.ui.components.LocalSnackbar provides snackbar) {
    if (useRail) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxSize()) {
                if (isTopLevel) WideNavigationRail {
                    topLevels.forEach { t ->
                        val selected = dest?.hasRoute(t.cls) == true
                        WideNavigationRailItem(
                            selected = selected,
                            onClick = { nav.tab(t.route) },
                            icon = { ItemIcon(t, selected) },
                            label = { Text(stringResource(t.label)) },
                            railExpanded = false,
                        )
                    }
                }
                // The rail already handled the start inset (display cutout, gesture area).
                host(Modifier.weight(1f).let { if (isTopLevel) it.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else it })
            }
        }
    } else {
        Scaffold(
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (isTopLevel) ShortNavigationBar(
                    arrangement = if (wide) ShortNavigationBarArrangement.Centered else ShortNavigationBarArrangement.EqualWeight,
                ) {
                    topLevels.forEach { t ->
                        val selected = dest?.hasRoute(t.cls) == true
                        ShortNavigationBarItem(
                            selected = selected,
                            onClick = { nav.tab(t.route) },
                            icon = { ItemIcon(t, selected) },
                            label = { Text(stringResource(t.label)) },
                            iconPosition = if (wide) NavigationItemIconPosition.Start else NavigationItemIconPosition.Top,
                        )
                    }
                }
            },
        ) { padding ->
            host(Modifier.padding(padding).consumeWindowInsets(padding))
        }
    }
    }
}

/** Gives a destination's content its animated scope, for shared-bounds (container transform) modifiers. */
@Composable
private fun Dest(scope: AnimatedVisibilityScope, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalNavAnimatedScope provides scope, content = content)

/** Maps an error key from a failed action to a message for the snackbar. */
private fun actionError(key: String): Int = when (key) {
    "offline" -> R.string.act_offline
    "camera_offline" -> R.string.act_camera_offline
    "unauthorized", "http_401" -> R.string.link_unauthorized
    "locked", "http_429" -> R.string.act_locked
    "cal_full" -> R.string.act_cal_full
    else -> R.string.act_failed
}
