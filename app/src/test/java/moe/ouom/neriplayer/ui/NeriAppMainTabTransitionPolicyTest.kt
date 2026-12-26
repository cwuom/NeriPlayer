package moe.ouom.neriplayer.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.effect.glass.DRAWER_BACKGROUND_SINK_FRACTION
import moe.ouom.neriplayer.ui.effect.glass.DRAWER_RECESSED_CONTENT_SCALE
import moe.ouom.neriplayer.ui.navigation.DRAWER_DETAIL_OPEN_DURATION_MS
import moe.ouom.neriplayer.ui.navigation.MAIN_TAB_DETAIL_OPEN_DURATION_MS
import moe.ouom.neriplayer.ui.navigation.MainTabBackgroundMotion
import moe.ouom.neriplayer.ui.navigation.MainTabDetailHandoff
import moe.ouom.neriplayer.ui.navigation.MainTabLayerScenePhase
import moe.ouom.neriplayer.ui.navigation.mainTabDetailContentOffsetEasing
import moe.ouom.neriplayer.ui.navigation.resolveMainStartDestination
import moe.ouom.neriplayer.ui.navigation.shownMainTabRoute
import moe.ouom.neriplayer.ui.navigation.resolveMainTabBackgroundMotion
import moe.ouom.neriplayer.ui.navigation.resolveMainTabBackgroundMotionDurationMillis
import moe.ouom.neriplayer.ui.navigation.resolveMainTabBackgroundTransform
import moe.ouom.neriplayer.ui.navigation.resolveMainTabDetailHandoff
import moe.ouom.neriplayer.ui.navigation.resolveMainTabDetailInitialVisibility
import moe.ouom.neriplayer.ui.navigation.resolveMainTabLayerSceneOffsetFraction
import moe.ouom.neriplayer.ui.navigation.resolveMainTabLayerSceneTransform
import moe.ouom.neriplayer.ui.navigation.resolveMainTabTransitionDirection
import moe.ouom.neriplayer.ui.navigation.shouldAcceptObservedMainTabRoute
import moe.ouom.neriplayer.ui.navigation.shouldApplyPersistedStartupDestination
import moe.ouom.neriplayer.ui.navigation.shouldDispatchMainTabNavigation
import moe.ouom.neriplayer.ui.navigation.shouldUseInstantBiliUploaderPlaylistTransition
import moe.ouom.neriplayer.ui.navigation.shouldUseMainTabScaleTransition
import moe.ouom.neriplayer.ui.navigation.shouldBlockMainTabSceneInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeriAppMainTabTransitionPolicyTest {
    @Test
    fun `exiting and fully hidden tab scenes cannot receive input`() {
        assertTrue(shouldBlockMainTabSceneInput(MainTabLayerScenePhase.Exiting, 0f))
        assertTrue(shouldBlockMainTabSceneInput(MainTabLayerScenePhase.Exiting, 0.5f))
        assertTrue(shouldBlockMainTabSceneInput(MainTabLayerScenePhase.Entering, 1f))
        assertTrue(shouldBlockMainTabSceneInput(MainTabLayerScenePhase.Entering, -1f))
        assertFalse(shouldBlockMainTabSceneInput(MainTabLayerScenePhase.Entering, 0.5f))
        assertFalse(shouldBlockMainTabSceneInput(MainTabLayerScenePhase.Settled, 0f))
    }

    @Test
    fun `instant detail handoff starts visible without changing restored detail behavior`() {
        assertFalse(
            resolveMainTabDetailInitialVisibility(
                restoredDetailVisibility = false,
                initiallyVisible = false
            )
        )
        assertTrue(
            resolveMainTabDetailInitialVisibility(
                restoredDetailVisibility = false,
                initiallyVisible = true
            )
        )
        assertTrue(
            resolveMainTabDetailInitialVisibility(
                restoredDetailVisibility = true,
                initiallyVisible = false
            )
        )
    }

    @Test
    fun `missing persisted startup route falls back to an available tab`() {
        assertEquals(
            Destinations.Home.route,
            resolveMainStartDestination(
                preferredRoute = null,
                showHomeTab = true,
                devModeEnabled = false
            )
        )
        assertEquals(
            Destinations.Explore.route,
            resolveMainStartDestination(
                preferredRoute = null,
                showHomeTab = false,
                devModeEnabled = false
            )
        )
    }

    @Test
    fun `without home and explore the app starts in the library`() {
        for (preferred in listOf(null, Destinations.Home.route, Destinations.Explore.route, Destinations.Debug.route)) {
            assertEquals(
                Destinations.Library.route,
                resolveMainStartDestination(preferred, showHomeTab = false, devModeEnabled = false, showExploreTab = false)
            )
        }
        assertEquals(
            Destinations.Settings.route,
            resolveMainStartDestination(
                Destinations.Settings.route, showHomeTab = false, devModeEnabled = false, showExploreTab = false
            )
        )
    }

    @Test
    fun `a shortcut to a hidden explore page opens the start page instead`() {
        val explore = Destinations.Explore.route
        val library = Destinations.Library.route
        assertEquals(explore, shownMainTabRoute(explore, showExploreTab = true, fallback = library))
        assertEquals(library, shownMainTabRoute(explore, showExploreTab = false, fallback = library))
        assertEquals(
            Destinations.Settings.route,
            shownMainTabRoute(Destinations.Settings.route, showExploreTab = false, fallback = library)
        )
    }

    @Test
    fun `persisted non home routes are valid startup destinations`() {
        listOf(
            Destinations.Explore.route,
            Destinations.Library.route,
            Destinations.Settings.route
        ).forEach { route ->
            assertEquals(
                route,
                resolveMainStartDestination(
                    preferredRoute = route,
                    showHomeTab = true,
                    devModeEnabled = false
                )
            )
        }
    }

    @Test
    fun `late persisted route replaces only the untouched fallback tab`() {
        assertTrue(
            shouldApplyPersistedStartupDestination(
                awaitingPersistedRoute = true,
                currentRoute = Destinations.Home.route,
                initialFallbackRoute = Destinations.Home.route,
                resolvedPersistedRoute = Destinations.Settings.route
            )
        )
        assertFalse(
            shouldApplyPersistedStartupDestination(
                awaitingPersistedRoute = true,
                currentRoute = Destinations.Library.route,
                initialFallbackRoute = Destinations.Home.route,
                resolvedPersistedRoute = Destinations.Settings.route
            )
        )
        assertFalse(
            shouldApplyPersistedStartupDestination(
                awaitingPersistedRoute = false,
                currentRoute = Destinations.Home.route,
                initialFallbackRoute = Destinations.Home.route,
                resolvedPersistedRoute = Destinations.Settings.route
            )
        )
    }

    @Test
    fun `later tabs retain their forward navigation order`() {
        assertEquals(
            1,
            resolveMainTabTransitionDirection(
                initialRoute = Destinations.Explore.route,
                targetRoute = Destinations.Settings.route
            )
        )
    }

    @Test
    fun `earlier tabs retain their backward navigation order`() {
        assertEquals(
            -1,
            resolveMainTabTransitionDirection(
                initialRoute = Destinations.Settings.route,
                targetRoute = Destinations.Library.route
            )
        )
    }

    @Test
    fun `tab scene offsets preserve directional continuity across animation frames`() {
        assertEquals(
            -0.4f,
            resolveMainTabLayerSceneOffsetFraction(
                phase = MainTabLayerScenePhase.Exiting,
                direction = 1,
                progress = 0.4f
            ),
            0f
        )
        assertEquals(
            0.6f,
            resolveMainTabLayerSceneOffsetFraction(
                phase = MainTabLayerScenePhase.Entering,
                direction = 1,
                progress = 0.4f
            ),
            0f
        )
        assertEquals(
            0f,
            resolveMainTabLayerSceneOffsetFraction(
                phase = MainTabLayerScenePhase.Settled,
                direction = -1,
                progress = 0.4f
            ),
            0f
        )
    }

    @Test
    fun `only tablet smallest width enables in place tab scale transition`() {
        listOf(0, 360, 480, 599).forEach { smallestWidth ->
            assertFalse(shouldUseMainTabScaleTransition(smallestWidth))
        }
        listOf(600, 800, 1280).forEach { smallestWidth ->
            assertTrue(shouldUseMainTabScaleTransition(smallestWidth))
        }
    }

    @Test
    fun `tab scenes scale and fade identically in either navigation direction`() {
        listOf(-1, 1).forEach { direction ->
            val entering = resolveMainTabLayerSceneTransform(
                resolveMainTabLayerSceneOffsetFraction(MainTabLayerScenePhase.Entering, direction, 0.4f)
            )
            val exiting = resolveMainTabLayerSceneTransform(
                resolveMainTabLayerSceneOffsetFraction(MainTabLayerScenePhase.Exiting, direction, 0.4f)
            )
            assertEquals(0.4f, entering.alpha, 0.0001f)
            assertEquals(0.6f, exiting.alpha, 0.0001f)
            assertTrue(entering.scale < exiting.scale)
            assertTrue(entering.scale > 0.94f && exiting.scale < 1f)
        }
        val visible = resolveMainTabLayerSceneTransform(0f)
        val hidden = resolveMainTabLayerSceneTransform(1f)
        assertEquals(1f, visible.scale, 0f)
        assertEquals(1f, visible.alpha, 0f)
        assertEquals(0.94f, hidden.scale, 0f)
        assertEquals(0f, hidden.alpha, 0f)
        assertEquals(hidden, resolveMainTabLayerSceneTransform(-2f))
    }

    @Test
    fun `new tab intent is dispatched before stale navigation catches up`() {
        assertTrue(
            shouldDispatchMainTabNavigation(
                currentRoute = Destinations.Home.route,
                pendingRoute = Destinations.Explore.route,
                targetRoute = Destinations.Home.route
            )
        )
        assertFalse(
            shouldDispatchMainTabNavigation(
                currentRoute = Destinations.Home.route,
                pendingRoute = Destinations.Explore.route,
                targetRoute = Destinations.Explore.route
            )
        )
        assertFalse(
            shouldAcceptObservedMainTabRoute(
                observedRoute = Destinations.Explore.route,
                pendingRoute = Destinations.Home.route
            )
        )
        assertTrue(
            shouldAcceptObservedMainTabRoute(
                observedRoute = Destinations.Home.route,
                pendingRoute = Destinations.Home.route
            )
        )
    }

    @Test
    fun `non tab and same tab navigation do not use tab slide`() {
        assertNull(
            resolveMainTabTransitionDirection(
                initialRoute = Destinations.Library.route,
                targetRoute = Destinations.Library.route
            )
        )
        assertNull(
            resolveMainTabTransitionDirection(
                initialRoute = Destinations.Library.route,
                targetRoute = Destinations.PlaybackStats.route
            )
        )
    }

    @Test
    fun `main tab and transparent detail use paired vertical handoff`() {
        assertEquals(
            MainTabDetailHandoff.OPEN_DETAIL,
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.Library.route,
                targetRoute = Destinations.Recent.route
            )
        )
        assertEquals(
            MainTabDetailHandoff.OPEN_DETAIL,
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.Library.route,
                targetRoute = Destinations.PlaybackStats.route
            )
        )
        assertEquals(
            MainTabDetailHandoff.OPEN_DETAIL,
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.Home.route,
                targetRoute = Destinations.NeteaseAlbumDetail.route
            )
        )
        assertEquals(
            MainTabDetailHandoff.RETURN_TO_TAB,
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.PlaybackStats.route,
                targetRoute = Destinations.Library.route
            )
        )
        assertEquals(
            MainTabDetailHandoff.RETURN_TO_TAB,
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.NeteaseAlbumDetail.route,
                targetRoute = Destinations.Home.route
            )
        )
    }

    @Test
    fun `tab slide and incomplete routes do not use detail handoff`() {
        assertNull(
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.Library.route,
                targetRoute = Destinations.Settings.route
            )
        )
        assertNull(
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.Library.route,
                targetRoute = Destinations.Library.route
            )
        )
        assertNull(
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.Library.route,
                targetRoute = "unknown_detail"
            )
        )
        assertNull(
            resolveMainTabDetailHandoff(
                initialRoute = Destinations.Library.route,
                targetRoute = null
            )
        )
    }

    @Test
    fun `Bili uploader and playlist navigation skips the overlapping detail transition`() {
        assertTrue(
            shouldUseInstantBiliUploaderPlaylistTransition(
                initialRoute = Destinations.BiliUploaderDetail.route,
                targetRoute = Destinations.BiliPlaylistDetail.route
            )
        )
        assertTrue(
            shouldUseInstantBiliUploaderPlaylistTransition(
                initialRoute = Destinations.BiliPlaylistDetail.route,
                targetRoute = Destinations.BiliUploaderDetail.route
            )
        )
        assertFalse(
            shouldUseInstantBiliUploaderPlaylistTransition(
                initialRoute = Destinations.NeteaseArtistDetail.route,
                targetRoute = Destinations.NeteaseAlbumDetail.route
            )
        )
    }

    @Test
    fun `coherent feedback keeps the existing full height handoff`() {
        val motion = resolveMainTabBackgroundMotion(
            route = Destinations.Recent.route,
            coherentFeedbackEnabled = true
        )
        val transform = resolveMainTabBackgroundTransform(motion, progress = 1f)

        assertEquals(MainTabBackgroundMotion.COHERENT_EXIT, motion)
        assertEquals(-1f, transform.translationYFraction, 0f)
        assertEquals(1f, transform.scale, 0f)
        assertEquals(1f, transform.alpha, 0f)
        assertEquals(
            MAIN_TAB_DETAIL_OPEN_DURATION_MS,
            resolveMainTabBackgroundMotionDurationMillis(
                targetProgress = 1f,
                coherentFeedbackEnabled = true,
                debugSceneVisible = false
            )
        )
    }

    @Test
    fun `default detail motion keeps the page position and scales only its content`() {
        val drawerRoutes = listOf(
            Destinations.PlaylistDetail.route,
            Destinations.BiliPlaylistDetail.route,
            Destinations.LocalPlaylistDetail.route,
            Destinations.Recent.route,
            Destinations.PlaybackStats.route,
            Destinations.DownloadManager.route,
            Destinations.DownloadProgress.route,
            Destinations.ModPage.route
        )

        drawerRoutes.forEach { route ->
            assertEquals(
                route,
                MainTabBackgroundMotion.DRAWER_SINK,
                resolveMainTabBackgroundMotion(
                    route = route,
                    coherentFeedbackEnabled = false
                )
            )
        }

        val midpoint = resolveMainTabBackgroundTransform(
            motion = MainTabBackgroundMotion.DRAWER_SINK,
            progress = 0.5f
        )
        val settled = resolveMainTabBackgroundTransform(
            motion = MainTabBackgroundMotion.DRAWER_SINK,
            progress = 1f
        )
        assertEquals(DRAWER_BACKGROUND_SINK_FRACTION / 2f, midpoint.translationYFraction, 0f)
        assertEquals(
            1f - (1f - DRAWER_RECESSED_CONTENT_SCALE) / 2f,
            midpoint.scale,
            0f
        )
        assertEquals(1f, midpoint.alpha, 0f)
        assertEquals(DRAWER_BACKGROUND_SINK_FRACTION, settled.translationYFraction, 0f)
        assertEquals(DRAWER_RECESSED_CONTENT_SCALE, settled.scale, 0f)
        assertEquals(1f, settled.alpha, 0f)
        assertEquals(
            DRAWER_DETAIL_OPEN_DURATION_MS,
            resolveMainTabBackgroundMotionDurationMillis(
                targetProgress = 1f,
                coherentFeedbackEnabled = false,
                debugSceneVisible = false
            )
        )
    }

    @Test
    fun `default debug child keeps the debug home content in the drawer background`() {
        val motion = resolveMainTabBackgroundMotion(
            route = Destinations.DebugListenTogether.route,
            coherentFeedbackEnabled = false
        )
        val transform = resolveMainTabBackgroundTransform(motion, progress = 1f)

        assertEquals(MainTabBackgroundMotion.DRAWER_SINK, motion)
        assertEquals(DRAWER_BACKGROUND_SINK_FRACTION, transform.translationYFraction, 0f)
        assertEquals(DRAWER_RECESSED_CONTENT_SCALE, transform.scale, 0f)
        assertEquals(1f, transform.alpha, 0f)
        assertEquals(
            DRAWER_DETAIL_OPEN_DURATION_MS,
            resolveMainTabBackgroundMotionDurationMillis(
                targetProgress = 1f,
                coherentFeedbackEnabled = false,
                debugSceneVisible = true
            )
        )
    }

    @Test
    fun `detail handoff curve is nonlinear like playlist opening motion`() {
        val midpoint = mainTabDetailContentOffsetEasing().transform(0.5f)

        assertEquals(
            FastOutSlowInEasing.transform(0.5f),
            midpoint,
            0f
        )
        assertTrue(
            "Detail handoff easing must be nonlinear",
            midpoint != 0.5f
        )
    }
}
