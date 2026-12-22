package moe.ouom.neriplayer.ui.component.navigation

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w640dp-h440dp-land-mdpi")
class NeriLargeTopAppBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `short window headers keep a full action target and follow the original scroll state`() {
        var compact by mutableStateOf(true)
        var clicks = 0
        lateinit var state: TopAppBarState
        composeRule.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = roomyUnless(compact)
            }
            CompositionLocalProvider(LocalConfiguration provides config) {
                MaterialTheme {
                    state = rememberTopAppBarState()
                    NeriLargeTopAppBar(
                        title = { Text("Library") },
                        modifier = Modifier.testTag("bar"),
                        windowInsets = WindowInsets(0),
                        scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(state),
                        actions = {
                            IconButton(onClick = { clicks++ }, modifier = Modifier.testTag("action")) {
                                Text("A")
                            }
                        }
                    )
                }
            }
        }

        fun barHeight() = composeRule.onNodeWithTag("bar").getUnclippedBoundsInRoot().height
        assertEquals(96.dp, barHeight())
        composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit / 2 }
        assertEquals(72.dp, barHeight())
        composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit }
        assertEquals(48.dp, barHeight())
        composeRule.onNodeWithTag("action")
            .assertTouchHeightIsEqualTo(48.dp)
            .assertTouchWidthIsEqualTo(48.dp)
            .performTouchInput { click() }
        composeRule.runOnIdle {
            assertEquals(1, clicks)
            state.heightOffset = 0f
            compact = false
        }
        assertEquals(TopAppBarDefaults.LargeAppBarExpandedHeight, barHeight())
        composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit }
        assertEquals(TopAppBarDefaults.LargeAppBarCollapsedHeight, barHeight())
        composeRule.runOnIdle { compact = true }
        assertEquals(48.dp, barHeight())
        composeRule.runOnIdle { state.heightOffset += 1f }
        assertEquals(49.dp, barHeight())
        composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit / 2 }
        assertEquals(72.dp, barHeight())
        composeRule.runOnIdle { compact = false }
        composeRule.runOnIdle { assertEquals(0.5f, state.collapsedFraction, 0.01f) }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-mdpi")
    fun `short car screens and landscape phones both use the compact header`() {
        var uiMode by mutableStateOf(Configuration.UI_MODE_TYPE_NORMAL)
        val compact = mutableListOf<Boolean>()
        composeRule.setContent {
            val config = Configuration(LocalConfiguration.current).apply { this.uiMode = uiMode }
            CompositionLocalProvider(LocalConfiguration provides config) { compact += useCompactHeader() }
        }
        composeRule.runOnIdle { uiMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES }
        composeRule.runOnIdle { assertEquals(listOf(true, true), compact) }
    }

    /** 440dp 高的窗口对手机算矮，对车机仍放得下大标题，借此在同一窗口里切换两种标题栏 */
    private fun roomyUnless(compact: Boolean): Int =
        if (compact) Configuration.UI_MODE_TYPE_NORMAL else Configuration.UI_MODE_TYPE_CAR

    @Test
    @Config(sdk = [28, 35])
    fun `large text keeps the collapse ratio when the header height changes`() {
        var compact by mutableStateOf(false)
        var shown by mutableStateOf(true)
        var title by mutableStateOf("Library")
        val heights = mutableListOf<Int>()
        lateinit var state: TopAppBarState
        composeRule.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = roomyUnless(compact)
            }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(1f, fontScale = 2f)
            ) {
                MaterialTheme {
                    state = rememberTopAppBarState()
                    if (shown) {
                        NeriLargeTopAppBar(
                            title = { Text(title) },
                            modifier = Modifier.onSizeChanged { heights += it.height },
                            windowInsets = WindowInsets(0),
                            scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(state)
                        )
                    }
                }
            }
        }

        fun switchTo(nextCompact: Boolean, reopen: Boolean) {
            if (reopen) composeRule.runOnIdle { shown = false }
            composeRule.runOnIdle {
                heights.clear()
                compact = nextCompact
                shown = true
            }
        }

        // 单行标题只高过矮窗口的标题行，两行标题连普通窗口的也放不下
        for (text in listOf("Library", "Library\nLibrary")) {
            composeRule.runOnIdle { title = text }
            for (fraction in listOf(1f, 0.5f, 0f)) {
                composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit * fraction }
                for (reopen in listOf(false, true)) for (nextCompact in listOf(true, false)) {
                    switchTo(nextCompact, reopen)
                    composeRule.runOnIdle {
                        val case = "$text at $fraction, compact=$nextCompact, reopen=$reopen, heights=$heights"
                        assertEquals(case, fraction, state.collapsedFraction, 0.01f)
                        // 高度只变一次，不会先露出标题再收回去
                        assertTrue(case, heights.size <= 1)
                    }
                }
            }
        }
    }
}
