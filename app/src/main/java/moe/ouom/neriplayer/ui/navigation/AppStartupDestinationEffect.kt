package moe.ouom.neriplayer.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavHostController
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.navigation.StartDestinationSnapshot
import moe.ouom.neriplayer.navigation.Destinations

internal fun startupHomeAvailability(
    international: Boolean?,
    layout: InternationalHomeLayout?,
    hasRecentUsage: Boolean?,
    domesticAvailable: Boolean
): Boolean? = when {
    international == null -> null
    !international -> domesticAvailable
    layout == null -> null
    hasRecentUsage != null -> layout.isHomeAvailable(hasRecentUsage)
    layout.hasOnlineSections -> true
    layout.visibleSections.isEmpty() -> false
    else -> null
}

internal fun resolvedStartupGraphRoute(
    preferredRoute: String?,
    homeAvailable: Boolean?,
    devModeEnabled: Boolean,
    exploreAvailable: Boolean? = true
): String? {
    if (preferredRoute == null) return null
    val route = resolveMainStartDestination(
        preferredRoute, homeAvailable != false, devModeEnabled, exploreAvailable != false
    )
    return route.takeUnless {
        it == Destinations.Home.route && homeAvailable == null || it == Destinations.Explore.route && exploreAvailable == null
    }
}

@Composable
internal fun rememberStartupGraphRoute(
    preferredRoute: String?,
    homeAvailable: Boolean?,
    devModeEnabled: Boolean,
    exploreAvailable: Boolean? = true
): String? {
    var savedRoute by rememberSaveable { mutableStateOf<String?>(null) }
    savedRoute?.let { return it }
    val route = resolvedStartupGraphRoute(preferredRoute, homeAvailable, devModeEnabled, exploreAvailable) ?: return null
    SideEffect { savedRoute = route }
    return route
}

internal data class StartupNavigationRoutes(val graphRoot: String, val preferred: String)

@Composable
internal fun rememberStartupNavigationRoutes(
    configured: String?,
    snapshot: StartDestinationSnapshot?,
    homeAvailable: Boolean?,
    devModeEnabled: Boolean,
    exploreAvailable: Boolean? = true
): StartupNavigationRoutes? {
    val preferred = configured ?: snapshot?.startDestination
    val root = rememberStartupGraphRoute(preferred, homeAvailable, devModeEnabled, exploreAvailable) ?: return null
    return StartupNavigationRoutes(root, preferred ?: root)
}

@Composable
internal fun AppStartupDestinationEffect(
    navController: NavHostController,
    observedRoute: () -> String?,
    showHomeTab: Boolean,
    effectiveStartDestination: String,
    defaultStartDestination: String?,
    navHostStartDestination: String,
    showExploreTab: Boolean = true
) {
    var awaitingPersistedStartDestination by rememberSaveable {
        mutableStateOf(defaultStartDestination == null)
    }
    val input = AppStartupDestinationInput(
        currentRoute = observedRoute(),
        showHomeTab = showHomeTab,
        effectiveStartDestination = effectiveStartDestination,
        defaultStartDestination = defaultStartDestination,
        navHostStartDestination = navHostStartDestination,
        awaitingPersistedStartDestination = awaitingPersistedStartDestination,
        showExploreTab = showExploreTab
    )
    AppStartupDestinationNavigationEffect(
        AppStartupDestinationNavigationOwner(navController, input) {
            awaitingPersistedStartDestination = false
        }
    )
}

internal data class AppStartupDestinationInput(
    val currentRoute: String?,
    val showHomeTab: Boolean,
    val effectiveStartDestination: String,
    val defaultStartDestination: String?,
    val navHostStartDestination: String,
    val awaitingPersistedStartDestination: Boolean,
    val showExploreTab: Boolean = true
) {
    val currentTabHidden: Boolean
        get() = !showHomeTab && currentRoute == Destinations.Home.route ||
            !showExploreTab && currentRoute == Destinations.Explore.route
}

internal data class AppStartupDestinationDecision(
    val route: String?,
    val replaceFallbackRoute: Boolean,
    val clearAwaitingPersistedRoute: Boolean
)

internal fun appStartupDestinationDecision(input: AppStartupDestinationInput): AppStartupDestinationDecision {
    val resolvedPersistedRoute = input.effectiveStartDestination.takeIf {
        input.defaultStartDestination != null
    }
    val shouldApplyPersistedRoute = shouldApplyPersistedStartupDestination(
        awaitingPersistedRoute = input.awaitingPersistedStartDestination,
        currentRoute = input.currentRoute,
        initialFallbackRoute = input.navHostStartDestination,
        resolvedPersistedRoute = resolvedPersistedRoute
    )
    val route = when {
        shouldApplyPersistedRoute -> resolvedPersistedRoute
        input.currentTabHidden -> input.effectiveStartDestination
        else -> null
    }
    return AppStartupDestinationDecision(
        route = route,
        replaceFallbackRoute = shouldApplyPersistedRoute,
        clearAwaitingPersistedRoute =
            input.defaultStartDestination != null && input.currentRoute != null
    )
}

internal fun AppStartupDestinationDecision.dispatch(
    onPersistedRouteResolved: () -> Unit,
    navigate: (String, Boolean) -> Unit
) {
    if (clearAwaitingPersistedRoute) onPersistedRouteResolved()
    route?.let { navigate(it, replaceFallbackRoute) }
}

internal class AppStartupDestinationNavigationOwner(
    private val navController: NavHostController,
    private val input: AppStartupDestinationInput,
    private val onPersistedRouteResolved: () -> Unit
) {
    val effectIdentity: Pair<NavHostController, AppStartupDestinationInput>
        get() = navController to input

    fun navigateIfNeeded() {
        appStartupDestinationDecision(input).dispatch(onPersistedRouteResolved) { route, replaceFallback ->
            navController.navigate(route) {
                popUpTo(navController.graph.startDestinationId) {
                    inclusive = replaceFallback
                    saveState = !replaceFallback
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }
}

@Composable
private fun AppStartupDestinationNavigationEffect(owner: AppStartupDestinationNavigationOwner) {
    LaunchedEffect(owner.effectIdentity) { owner.navigateIfNeeded() }
}
