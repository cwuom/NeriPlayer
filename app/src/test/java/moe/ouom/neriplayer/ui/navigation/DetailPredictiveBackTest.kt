package moe.ouom.neriplayer.ui.navigation

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassController
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.rememberAppNavigationVisibility
import moe.ouom.neriplayer.ui.rememberMainTabNavigationMotion
import moe.ouom.neriplayer.ui.theme.NeriMotionStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailPredictiveBackTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var nav: NavHostController
    private val dispatcher get() = rule.activity.onBackPressedDispatcher

    @Test
    fun coherentReturnKeepsBothPagesJoinedDuringDragCancelAndCommit() {
        checkReturn(Destinations.SongRecognition.route, coherent = true)
    }

    @Test
    fun drawerReturnRevealsTheTabWithoutShrinkingTheDetail() {
        checkReturn(Destinations.PlaybackStats.route, coherent = false)
    }

    @Test
    fun disabledPreviewWaitsForRelease() {
        rule.setContent { NavigationFixture(coherent = true, preview = false) }
        rule.runOnIdle { nav.navigate(Destinations.SongRecognition.route) }
        val full = bounds("detail")
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        drag(0.6f)
        assertEquals(full, bounds("detail"))
        rule.runOnIdle { dispatcher.onBackPressed() }
        rule.onNodeWithTag("detail").assertDoesNotExist()
        assertEquals(full, bounds("tab"))
    }

    @Test
    fun backBetweenTwoModLinksKeepsBothEntriesFullWidth() {
        rule.setContent { NavigationFixture(coherent = true) }
        rule.runOnIdle { nav.navigate("mod_page/first") }
        val full = bounds("detail")
        rule.runOnIdle { nav.navigate("mod_page/second") }
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        drag(0.4f)
        assertJoinedDetails(full)
        rule.runOnIdle { dispatcher.onBackPressed() }
        assertEquals(full, bounds("detail"))
        rule.runOnIdle { assertEquals("first", nav.currentBackStackEntry?.arguments?.getString("link")) }
    }

    @Test
    fun standaloneHostKeepsDetailsJoinedWithoutAMainTabLayer() {
        val start = Destinations.SongRecognition.route
        val target = Destinations.PlaybackStats.route
        rule.setContent { NavigationFixture(coherent = true, start = start, standalone = true) }
        val full = bounds("detail")
        rule.runOnIdle { nav.navigate(target) }
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        drag(0.4f)
        assertJoinedDetails(full)
        rule.runOnIdle { dispatcher.dispatchOnBackCancelled() }
        assertEquals(full, bounds("detail"))
        rule.runOnIdle {
            assertEquals(target, nav.currentDestination?.route)
            dispatcher.dispatchOnBackStarted(event(0f))
        }
        drag(0.6f)
        assertJoinedDetails(full)
        rule.runOnIdle { dispatcher.onBackPressed() }
        assertEquals(full, bounds("detail"))
        rule.runOnIdle { assertEquals(start, nav.currentDestination?.route) }
    }

    private fun assertJoinedDetails(full: Rect) {
        val pages = rule.onAllNodesWithTag("detail").fetchSemanticsNodes()
            .map { it.boundsInRoot }.sortedBy { it.top }
        assertEquals(2, pages.size)
        pages.forEach { assertEquals(full.width, it.width, 1f) }
        assertTrue(pages.last().top > full.top && pages.last().top < full.bottom)
        assertEquals(pages.first().bottom, pages.last().top, 1f)
    }

    @Test
    fun cleanDebugReturnUsesTheSameCurveOnBothPages() {
        val previousStyle = NeriMotionStyle.clean
        try {
            NeriMotionStyle.clean = true
            rule.setContent { NavigationFixture(coherent = true, start = Destinations.Debug.route) }
            rule.runOnIdle { nav.navigate(Destinations.DebugLogsList.route) }
            val full = bounds("detail")
            rule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
            drag(0.35f)
            assertFrame(full, coherent = true)
            rule.runOnIdle { dispatcher.dispatchOnBackCancelled() }
            assertEquals(full, bounds("detail"))
        } finally {
            NeriMotionStyle.clean = previousStyle
        }
    }

    @Test
    fun cancelPredictiveBackDuringDetailOpening() = interruptOpening(commit = false)

    @Test
    fun commitPredictiveBackDuringDetailOpening() = interruptOpening(commit = true)

    private fun interruptOpening(commit: Boolean) {
        rule.setContent { NavigationFixture(coherent = true) }
        val full = bounds("tab")
        rule.mainClock.autoAdvance = false
        rule.runOnIdle { nav.navigate(Destinations.SongRecognition.route) }
        rule.mainClock.advanceTimeBy(100)
        assertFrame(full, coherent = true)
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        drag(0.4f)
        repeat(14) {
            rule.mainClock.advanceTimeByFrame()
            assertFrame(full, coherent = true)
        }
        val forward = bounds("detail").top
        drag(0.2f)
        rule.mainClock.advanceTimeBy(64)
        val releaseTop = assertFrame(full, coherent = true)
        assertTrue(releaseTop < forward)
        assertRelease(full, releaseTop, commit)
        rule.mainClock.autoAdvance = true
        assertEquals(full, bounds(if (commit) "tab" else "detail"))
        val expected = if (commit) Destinations.Explore.route else Destinations.SongRecognition.route
        rule.runOnIdle { assertEquals(expected, nav.currentDestination?.route) }
    }

    @Test
    fun modPageStaysJoinedToTheTabThroughRelease() {
        rule.setContent { NavigationFixture(coherent = true) }
        rule.runOnIdle { nav.navigate("mod_page/sample") }
        val full = bounds("detail")
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        drag(0.25f)
        val releaseTop = assertFrame(full, coherent = true)
        rule.mainClock.autoAdvance = false
        assertRelease(full, releaseTop, commit = true)
    }

    private fun assertRelease(full: Rect, releaseTop: Float, commit: Boolean) {
        rule.runOnIdle {
            if (commit) dispatcher.onBackPressed() else dispatcher.dispatchOnBackCancelled()
        }
        var previous = releaseTop
        var movingFrames = 0
        // 打断开场时，详情页滑出屏幕后还要等原转场结束才会移除
        repeat(32) {
            rule.mainClock.advanceTimeByFrame()
            val pages = rule.onAllNodesWithTag("detail").fetchSemanticsNodes()
            assertTrue("duplicate detail pages", pages.size <= 1)
            val detail = pages.singleOrNull()?.boundsInRoot
            val top = if (commit && (detail == null || detail.top >= full.bottom)) {
                assertEquals(full, bounds("tab"))
                full.bottom
            } else if (!commit && detail == full) {
                assertTrue("tab still visible after cancel", bounds("tab").bottom <= full.top + 1f)
                full.top
            } else {
                val current = assertFrame(full, coherent = true)
                if (current != previous) movingFrames++
                current
            }
            val correctDirection = if (commit) top >= previous else top <= previous
            assertTrue("unexpected movement from $previous to $top (commit=$commit)", correctDirection)
            previous = top
        }
        assertTrue("expected intermediate movement after release, got $movingFrames frames", movingFrames > 1)
        if (commit) {
            rule.onNodeWithTag("detail").assertDoesNotExist()
        } else {
            assertEquals(full, bounds("detail"))
        }
    }

    private fun checkReturn(route: String, coherent: Boolean) {
        rule.setContent { NavigationFixture(coherent) }
        rule.runOnIdle { nav.navigate(route) }
        val full = bounds("detail")
        rule.runOnIdle { dispatcher.dispatchOnBackStarted(event(0f)) }
        drag(0.4f)
        rule.runOnIdle {
            PagePictures.save("navigation-back-$route", rule.activity.window.decorView)
        }
        val forward = assertFrame(full, coherent)
        drag(0.2f)
        assertTrue(assertFrame(full, coherent) < forward)
        rule.runOnIdle { dispatcher.dispatchOnBackCancelled() }
        assertEquals(full, bounds("detail"))
        rule.runOnIdle {
            assertEquals(route, nav.currentDestination?.route)
            dispatcher.dispatchOnBackStarted(event(0f))
        }
        drag(0.35f)
        assertFrame(full, coherent)
        rule.runOnIdle { dispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithTag("detail").assertDoesNotExist()
        assertEquals(full, bounds("tab"))
        rule.runOnIdle { assertEquals(Destinations.Explore.route, nav.currentDestination?.route) }
    }

    private fun event(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    private fun drag(progress: Float) {
        rule.runOnIdle { dispatcher.dispatchOnBackProgressed(event(progress)) }
        rule.waitForIdle()
    }

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun assertFrame(full: Rect, coherent: Boolean): Float {
        val detail = bounds("detail")
        assertEquals("detail width at $detail", full.width, detail.width, 1f)
        assertTrue("expected a partial return, got $detail", detail.top > full.top && detail.top < full.bottom)
        if (coherent) assertEquals("gap between pages", detail.top, bounds("tab").bottom, 1f)
        return detail.top
    }

    @Composable
    private fun NavigationFixture(
        coherent: Boolean,
        start: String = Destinations.Explore.route,
        preview: Boolean = true,
        standalone: Boolean = false
    ) {
        nav = rememberNavController()
        val visibility = rememberAppNavigationVisibility(nav, LocalLifecycleOwner.current)
        val motion = rememberMainTabNavigationMotion(visibility, coherent)
        val renderer = remember(motion) {
            AppNavigationSceneRenderer(
                AdvancedGlassController(35, false, false, false), null, 0f, 1f, coherent,
                { visibility.value.currentRoute }, { visibility.value.routes }, motion
            )
        }
        if (standalone) {
            AppNavigationGraph(fixtureOwner(renderer, coherent, start))
            return
        }
        val returnMotion = remember(motion) { MainTabReturnMotion(motion) }
        CompositionLocalProvider(LocalMainTabReturnMotion provides returnMotion) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                val height = remember { mutableIntStateOf(0) }
                Box(
                    Modifier.fillMaxSize()
                        .onSizeChanged { height.intValue = it.height }
                        .offset { returnMotion.offsetFor(height.intValue) }
                        .background(Color(0xFF8FCDDC))
                        .testTag("tab")
                ) {
                    Text("Explore", Modifier.align(Alignment.Center).padding(12.dp))
                }
                PredictiveBackPreviewGate(previewEnabled = preview) {
                    AppNavigationGraph(fixtureOwner(renderer, coherent, start))
                }
            }
        }
    }

    private fun fixtureOwner(
        renderer: AppNavigationSceneRenderer,
        coherent: Boolean,
        start: String
    ): AppNavigationGraphOwner {
        val presentation = AppNavigationGraphPresentation(start, coherent, true) { route, _ ->
            renderer.run {
                RenderNavHostScene(route) {
                    Box(Modifier.fillMaxSize().background(Color(0xFFFFD9B1)).testTag("detail")) {
                        Text(route.orEmpty(), Modifier.padding(16.dp))
                    }
                }
            }
        }
        return AppNavigationGraphOwner(
            nav, presentation, AppNavigationMediaActions({ _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, {}, {}, {})
        )
    }
}
