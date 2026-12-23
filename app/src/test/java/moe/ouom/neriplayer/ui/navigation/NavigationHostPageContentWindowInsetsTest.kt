package moe.ouom.neriplayer.ui.navigation

import android.app.Application
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "zh-rCN-sw360dp-w360dp-h800dp-mdpi"
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NavigationHostPageContentWindowInsetsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var composeView: View
    private var density = 1f

    @Test
    @Config(qualifiers = "zh-rCN-sw720dp-w1280dp-h720dp-land-mdpi")
    fun landscapeRailContentClearsVisibleBottomAndSideNavigationBars() {
        composeRule.setContent {
            val view = LocalView.current
            SideEffect { composeView = view }
            Box(Modifier.fillMaxSize().testTag(HostTag)) {
                AppAdaptiveNavigationContent(
                    useNavigationRail = true,
                    showNowPlaying = { false },
                    offlineMode = false,
                    railContent = {},
                    modifier = Modifier.fillMaxSize()
                ) {}
            }
        }
        composeRule.waitForIdle()
        dispatchSystemBars()
        composeRule.waitForIdle()

        val host = composeRule.onNodeWithTag(HostTag).fetchSemanticsNode().boundsInRoot
        val content = composeRule.onNodeWithTag("appNavigationContent").fetchSemanticsNode().boundsInRoot
        assertEquals(host.bottom - SystemBars.bottom, content.bottom, 0.5f)
        assertEquals(host.right - SystemBars.right, content.right, 0.5f)
    }

    @Test
    fun pageViewportReachesBelowGestureBarWhileKeepingSideAndTopInsets() {
        composeRule.setContent {
            val view = LocalView.current
            val localDensity = LocalDensity.current
            SideEffect {
                composeView = view
                density = localDensity.density
            }
            // 导航宿主提供的预留高度已包含底栏和手势条
            CompositionLocalProvider(LocalMiniPlayerHeight provides MiniPlayerReserve) {
                Box(Modifier.fillMaxSize().testTag(HostTag)) {
                    Scaffold(
                        contentWindowInsets = NavigationHostPageContentWindowInsets,
                        topBar = {
                            TopAppBar(
                                title = { Text("Detail") },
                                windowInsets = WindowInsets.statusBars
                            )
                        }
                    ) { padding ->
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(padding),
                            contentPadding = PaddingValues(bottom = LocalMiniPlayerHeight.current)
                        ) {
                            items(count = RowCount, key = { it }) { index ->
                                Box(Modifier.fillMaxWidth().height(RowHeight).testTag(rowTag(index))) {
                                    Text("Row $index")
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        dispatchSystemBars()
        composeRule.waitForIdle()

        val host = composeRule.onNodeWithTag(HostTag).fetchSemanticsNode().boundsInRoot
        val scroller = composeRule.onNode(hasScrollToIndexAction())
        val viewport = scroller.fetchSemanticsNode().boundsInRoot
        assertEquals(
            "the scrolling viewport must extend under the gesture bar",
            host.bottom,
            viewport.bottom,
            0.5f
        )
        assertEquals("left navigation inset stays outside", host.left + SystemBars.left, viewport.left, 0.5f)
        assertEquals("right navigation inset stays outside", host.right - SystemBars.right, viewport.right, 0.5f)
        assertTrue("content stays below the status bar", viewport.top >= host.top + SystemBars.top)

        scroller.performScrollToIndex(RowCount - 1)
        composeRule.waitForIdle()
        val lastRow = composeRule.onNodeWithTag(rowTag(RowCount - 1)).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "the final row must still clear the bottom chrome reserve",
            lastRow.bottom <= host.bottom - MiniPlayerReserve.value * density + 0.5f
        )
    }

    private fun dispatchSystemBars() = composeRule.runOnIdle {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, SystemBars.top, 0, 0))
            .setInsets(
                WindowInsetsCompat.Type.navigationBars(),
                Insets.of(SystemBars.left, 0, SystemBars.right, SystemBars.bottom)
            )
            .setVisible(WindowInsetsCompat.Type.systemBars(), true)
            .build()
        ViewCompat.dispatchApplyWindowInsets(composeView, insets)
    }

    private fun rowTag(index: Int) = "page-insets-row-$index"

    private companion object {
        const val HostTag = "page-insets-host"
        const val RowCount = 24
        val RowHeight = 72.dp
        val MiniPlayerReserve = 112.dp
        val SystemBars = Insets.of(9, 24, 15, 32)
    }
}
