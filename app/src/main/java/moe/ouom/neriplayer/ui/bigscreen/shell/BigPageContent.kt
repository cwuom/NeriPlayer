package moe.ouom.neriplayer.ui.bigscreen.shell

import androidx.compose.runtime.Composable
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollectionPage
import moe.ouom.neriplayer.ui.bigscreen.home.BigHomePage
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryPage
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModPage
import moe.ouom.neriplayer.ui.bigscreen.search.BigSearchPage
import moe.ouom.neriplayer.ui.bigscreen.settings.BigSettingsPage

internal fun bigSectionOf(route: String): BigSection = when (route) {
    Destinations.Explore.route -> BigSection.Search
    Destinations.Library.route -> BigSection.Library
    Destinations.Settings.route -> BigSection.Settings
    else -> BigSection.Home
}

/** [homeHeader] 是首页最上面那一块，电视有，车机的播放器一直在旁边就不用 */
@Composable
internal fun BigPageContent(page: BigPage, state: BigAppState, homeHeader: (@Composable () -> Unit)? = null) = when (page) {
    is BigPage.Root -> BigRootPage(page.section, state, homeHeader)
    is BigPage.Songs -> BigCollectionPage(page.collection)
    is BigPage.Mod -> BigModPage(page.link)
}

@Composable
private fun BigRootPage(section: BigSection, state: BigAppState, homeHeader: (@Composable () -> Unit)?) = when (section) {
    BigSection.Search -> BigSearchPage()
    BigSection.Home -> BigHomePage(state, homeHeader)
    BigSection.Library -> BigLibraryPage()
    BigSection.Settings -> BigSettingsPage()
}
