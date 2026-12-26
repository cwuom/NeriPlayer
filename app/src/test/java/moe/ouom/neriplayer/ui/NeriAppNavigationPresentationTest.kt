package moe.ouom.neriplayer.ui

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.tab.home.HomeUsageSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class NeriAppNavigationPresentationTest {
    @Test
    fun `outgoing navigation owners remain active until their transition finishes`() {
        val home = entry("home")
        val detail = entry("local_playlist_detail/{playlistId}")
        val lifecycleOwner = Any()
        val transition = resolveAppNavigationVisibility(listOf(home, detail), detail, lifecycleOwner)
        assertEquals(setOf(home, detail, lifecycleOwner), transition.owners)
        assertEquals(setOf("home", "local_playlist_detail/{playlistId}"), transition.routes)
        assertSame(detail.destination, transition.destination)
        assertEquals("local_playlist_detail/{playlistId}", transition.currentRoute)

        val settled = resolveAppNavigationVisibility(listOf(detail), detail, lifecycleOwner)
        assertFalse(settled.owners.contains(home))
        assertEquals(setOf("local_playlist_detail/{playlistId}"), settled.routes)
    }

    @Test
    fun `empty transition falls back to the current navigation owner`() {
        val home = entry("home")
        val lifecycleOwner = Any()
        val current = resolveAppNavigationVisibility(emptyList(), home, lifecycleOwner)
        assertEquals(setOf(home, lifecycleOwner), current.owners)
        assertEquals(setOf("home"), current.routes)

        val startup = resolveAppNavigationVisibility(emptyList(), null, lifecycleOwner)
        assertEquals(setOf(lifecycleOwner), startup.owners)
        assertEquals(setOf<String?>(null), startup.routes)
        assertNull(startup.destination)
        assertNull(startup.currentRoute)
    }

    @Test
    fun `optional tabs preserve the order and permanent navigation destinations`() {
        val permanent = listOf(Destinations.Explore, Destinations.Library, Destinations.Settings)
        assertEquals(permanent, appMainTabItems(false, false).map { it.first })
        assertEquals(listOf(Destinations.Home) + permanent, appMainTabItems(true, false).map { it.first })
        assertEquals(permanent + Destinations.Debug, appMainTabItems(false, true).map { it.first })
        assertEquals(listOf(Destinations.Home) + permanent + Destinations.Debug,
            appMainTabItems(true, true).map { it.first })
        assertEquals(
            listOf(Destinations.Library, Destinations.Settings),
            appMainTabItems(showHomeTab = false, devModeEnabled = false, showExploreTab = false).map { it.first }
        )
    }

    @Test
    fun `a page whose tab is taken away is offline even with a connection`() {
        val shown = AppHomeAvailability(HomeUsageSnapshot(), hasRecentUsage = false, available = true, showHomeTab = true)
        val hidden = shown.copy(showHomeTab = false, showExploreTab = false)
        for (offline in listOf(false, true)) {
            assertEquals(offline, shown.homeOffline(offline))
            assertEquals(offline, shown.exploreOffline(offline))
            assertEquals(true, hidden.homeOffline(offline))
            assertEquals(true, hidden.exploreOffline(offline))
        }
    }

    @Test
    fun `cover blur takes priority and audio analysis follows the dynamic background`() {
        assertEquals(NowPlayingBackgroundMode(false, false), backgroundMode(false, false, true))
        assertEquals(NowPlayingBackgroundMode(false, false), backgroundMode(true, true, true))
        assertEquals(NowPlayingBackgroundMode(false, false), backgroundMode(false, true, false))
        assertEquals(NowPlayingBackgroundMode(true, false), backgroundMode(true, false, false))
        assertEquals(NowPlayingBackgroundMode(true, true), backgroundMode(true, false, true))
    }

    @Test
    fun `systems without runtime shaders neither show the background nor analyse audio for it`() {
        assertEquals(NowPlayingBackgroundMode(false, false), backgroundMode(true, false, true, shaders = false))
    }

    private fun backgroundMode(dynamic: Boolean, blur: Boolean, reactive: Boolean, shaders: Boolean = true) =
        resolveNowPlayingBackgroundMode(dynamic, blur, reactive, shaders)

    private fun entry(route: String): NavBackStackEntry {
        val destination = mock(NavDestination::class.java)
        `when`(destination.route).thenReturn(route)
        return mock(NavBackStackEntry::class.java).also { `when`(it.destination).thenReturn(destination) }
    }
}
