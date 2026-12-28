package moe.ouom.neriplayer.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import moe.ouom.neriplayer.navigation.Destinations

internal data class AppNavigationVisibility(
    val destination: NavDestination?,
    val currentRoute: String?,
    val routes: Set<String?>,
    val owners: Set<Any>,
    /** 用 singleTop 换参数时条目 id 不变，比较条目本身才看得出换了一页 */
    val currentEntry: NavBackStackEntry? = null
)

/** 以 State 返回：切换页面时只有真正读取它的地方重组，而不是整个导航宿主 */
@Composable
internal fun rememberAppNavigationVisibility(
    navController: NavHostController,
    lifecycleOwner: LifecycleOwner
): State<AppNavigationVisibility> {
    val backEntry = navController.currentBackStackEntryAsState()
    val visibleEntries = navController.visibleEntries.collectAsStateWithLifecycle()
    return remember(backEntry, visibleEntries, lifecycleOwner) {
        derivedStateOf(structuralEqualityPolicy()) {
            resolveAppNavigationVisibility(visibleEntries.value, backEntry.value, lifecycleOwner)
        }
    }
}

internal fun resolveAppNavigationVisibility(
    visibleEntries: List<NavBackStackEntry>,
    backEntry: NavBackStackEntry?,
    lifecycleOwner: Any
): AppNavigationVisibility {
    val destination = backEntry?.destination
    val currentRoute = destination?.route
    // 退出中的导航页仍需保留玻璃归属，空过渡才回退到当前页
    val owners = buildSet {
        if (visibleEntries.isNotEmpty()) addAll(visibleEntries) else backEntry?.let(::add)
        add(lifecycleOwner)
    }
    val routes = visibleEntries.mapTo(linkedSetOf()) { it.destination.route }
    routes.add(currentRoute)
    return AppNavigationVisibility(destination, currentRoute, routes, owners, backEntry)
}

internal fun appMainTabItems(
    showHomeTab: Boolean,
    devModeEnabled: Boolean,
    showExploreTab: Boolean = true
): List<Pair<Destinations, ImageVector>> =
    buildList {
        if (showHomeTab) add(Destinations.Home to Icons.Outlined.Home)
        if (showExploreTab) add(Destinations.Explore to Icons.Outlined.Search)
        add(Destinations.Library to Icons.Outlined.LibraryMusic)
        add(Destinations.Settings to Icons.Outlined.Settings)
        if (devModeEnabled) add(Destinations.Debug to Icons.Outlined.BugReport)
    }
