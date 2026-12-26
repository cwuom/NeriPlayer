package moe.ouom.neriplayer.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
    exploreAvailable: Boolean = true
): String? {
    if (preferredRoute == null) return null
    val route = resolveMainStartDestination(
        preferredRoute, homeAvailable != false, devModeEnabled, exploreAvailable
    )
    return route.takeUnless { it == Destinations.Home.route && homeAvailable == null }
}

@Composable
internal fun rememberStartupGraphRoute(
    preferredRoute: String?,
    homeAvailable: Boolean?,
    devModeEnabled: Boolean,
    exploreAvailable: Boolean = true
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
    exploreAvailable: Boolean = true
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
    rootRoute: MutableState<String>,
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
        showExploreTab = showExploreTab,
        rootRoute = rootRoute.value
    )
    AppStartupDestinationNavigationEffect(
        AppStartupDestinationNavigationOwner(navController, input, onRootReplaced = { rootRoute.value = it }) {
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
    val showExploreTab: Boolean = true,
    /** 栈底的标签，换过之后不再是 [navHostStartDestination] */
    val rootRoute: String = navHostStartDestination
) {
    val currentTabHidden: Boolean get() = isHidden(currentRoute)

    /** 藏起来的标签留在栈底，返回键就会一直退回它、又被送走，永远退不出应用 */
    val rootTabHidden: Boolean get() = isHidden(rootRoute) && isMainTabRoute(currentRoute)

    /** 设置里存着的起始页，还没读到时为 null */
    val persistedRoute: String? get() = effectiveStartDestination.takeIf { defaultStartDestination != null }

    val persistedRouteSettled: Boolean get() = defaultStartDestination != null && currentRoute != null

    /** 只有栈底藏起来时，把栈底换成 [route] 以后要回到用户正看着的标签 */
    fun reopenedAfter(route: String?): String? =
        currentRoute.takeIf { rootTabHidden && !currentTabHidden && it != route }

    private fun isHidden(route: String?): Boolean =
        !showHomeTab && route == Destinations.Home.route || !showExploreTab && route == Destinations.Explore.route
}

internal data class AppStartupDestinationDecision(
    val route: String?,
    val replaceFallbackRoute: Boolean,
    val clearAwaitingPersistedRoute: Boolean,
    /** 只换栈底时，换完再打开用户正看着的标签 */
    val reopenedRoute: String? = null
)

internal fun appStartupDestinationDecision(input: AppStartupDestinationInput): AppStartupDestinationDecision {
    val shouldApplyPersistedRoute = shouldApplyPersistedStartupDestination(
        awaitingPersistedRoute = input.awaitingPersistedStartDestination,
        currentRoute = input.currentRoute,
        initialFallbackRoute = input.navHostStartDestination,
        resolvedPersistedRoute = input.persistedRoute
    )
    if (shouldApplyPersistedRoute) {
        return AppStartupDestinationDecision(
            route = input.persistedRoute,
            replaceFallbackRoute = true,
            clearAwaitingPersistedRoute = input.persistedRouteSettled
        )
    }
    val route = input.effectiveStartDestination.takeIf { input.rootTabHidden || input.currentTabHidden }
    return AppStartupDestinationDecision(
        route = route,
        replaceFallbackRoute = input.rootTabHidden,
        clearAwaitingPersistedRoute = input.persistedRouteSettled,
        reopenedRoute = input.reopenedAfter(route)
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
    private val onRootReplaced: (String) -> Unit,
    private val onPersistedRouteResolved: () -> Unit
) {
    val effectIdentity: Pair<NavHostController, AppStartupDestinationInput>
        get() = navController to input

    fun navigateIfNeeded() {
        val decision = appStartupDestinationDecision(input)
        decision.dispatch(onPersistedRouteResolved) { route, replaceFallback ->
            navController.navigate(route) {
                popUpTo(input.rootRoute) {
                    inclusive = replaceFallback
                    saveState = !replaceFallback
                }
                launchSingleTop = true
                restoreState = true
            }
            if (replaceFallback) onRootReplaced(route)
            decision.reopenedRoute?.let { navController.navigate(it) { launchSingleTop = true } }
        }
    }
}

@Composable
private fun AppStartupDestinationNavigationEffect(owner: AppStartupDestinationNavigationOwner) {
    LaunchedEffect(owner.effectIdentity) { owner.navigateIfNeeded() }
}
