package moe.ouom.neriplayer.ui.navigation

import android.content.ComponentCallbacks2
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.appMainTabItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("DEPRECATION")
class AppMainTabRetentionTest {
    @Test
    fun `small heaps and low memory devices keep nothing`() {
        assertEquals(MainTabRetention(), resolveMainTabRetention(lowRamDevice = true, memoryClassMb = 512))
        assertEquals(MainTabRetention(), resolveMainTabRetention(lowRamDevice = false, memoryClassMb = 128))
    }

    @Test
    fun `ordinary devices keep pages and build the ones behind the bottom bar`() {
        val retention = resolveMainTabRetention(lowRamDevice = false, memoryClassMb = 192)
        assertTrue(retention.keepsHiddenPages)
        assertFalse("调试页按需创建", Destinations.Debug.route in retention.prewarmRoutes)
        assertTrue(Destinations.Library.route in retention.prewarmRoutes)
    }

    @Test
    fun `a tab missing from the navigation is not built ahead`() {
        val withoutHome = appMainTabItems(showHomeTab = false, devModeEnabled = true).map { (tab, _) -> tab.route }

        assertEquals(
            listOf(Destinations.Library.route, Destinations.Explore.route, Destinations.Settings.route),
            resolveMainTabRetention(lowRamDevice = false, memoryClassMb = 192, tabRoutes = withoutHome).prewarmRoutes
        )
    }

    @Test
    fun `leaving the app keeps the pages while real memory pressure drops them`() {
        assertFalse(releasesHiddenMainTabs(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(releasesHiddenMainTabs(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertTrue(releasesHiddenMainTabs(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(releasesHiddenMainTabs(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(releasesHiddenMainTabs(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertTrue(releasesHiddenMainTabs(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun `the app counts as quiet only some time after the last touch`() {
        var now = 10_000L
        val quiet = AppInteractionQuiet { now }
        assertTrue("一直没人碰过", quiet.isQuiet())
        quiet.markTouch()
        now += 400L
        assertFalse(quiet.isQuiet())
        now += 900L
        assertTrue(quiet.isQuiet())
    }
}
