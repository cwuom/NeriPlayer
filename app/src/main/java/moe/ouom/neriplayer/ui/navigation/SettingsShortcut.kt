package moe.ouom.neriplayer.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage

/** 从首页或探索页直达某个设置页；记住来处，返回时回到原来的标签页 */
@Stable
internal class SettingsShortcut(page: SettingsPage? = null, origin: String? = null) {
    var page by mutableStateOf(page)
        private set
    var origin by mutableStateOf(origin)
        private set

    fun open(page: SettingsPage, origin: String) {
        this.page = page
        this.origin = origin
    }

    fun consume() {
        page = null
    }
}

private val SettingsShortcutSaver = listSaver<SettingsShortcut, String?>(
    save = { listOf(it.page?.name, it.origin) },
    restore = { (page, origin) -> SettingsShortcut(SettingsPage.entries.firstOrNull { it.name == page }, origin) }
)

@Composable
internal fun rememberSettingsShortcut(): SettingsShortcut =
    rememberSaveable(saver = SettingsShortcutSaver) { SettingsShortcut() }

/** 首页标签可能已被隐藏，那时回到探索页 */
internal fun settingsShortcutReturnRoute(origin: String?, showHomeTab: Boolean): String =
    if (origin == Destinations.Explore.route || !showHomeTab) Destinations.Explore.route else Destinations.Home.route
