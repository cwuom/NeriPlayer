package moe.ouom.neriplayer.ui.navigation

import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsShortcutTest {
    @Test
    fun `a page opened from explore returns to explore`() {
        val shortcut = SettingsShortcut()
        shortcut.open(SettingsPage.Accounts, Destinations.Explore.route)
        assertEquals(SettingsPage.Accounts, shortcut.page)

        shortcut.consume()
        assertNull(shortcut.page)
        assertEquals(Destinations.Explore.route, settingsShortcutReturnRoute(shortcut.origin, showHomeTab = true))
    }

    @Test
    fun `home is the return target unless its tab is hidden`() {
        assertEquals(Destinations.Home.route, settingsShortcutReturnRoute(Destinations.Home.route, showHomeTab = true))
        assertEquals(Destinations.Explore.route, settingsShortcutReturnRoute(Destinations.Home.route, showHomeTab = false))
        assertEquals(Destinations.Home.route, settingsShortcutReturnRoute(null, showHomeTab = true))
    }
}
