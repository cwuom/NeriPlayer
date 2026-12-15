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
@Config(sdk = [35], application = Application::class, qualifiers = "w640dp-h320dp-land-mdpi")
class NeriLargeTopAppBarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `short car headers keep a full action target and follow the original scroll state`() {
        var car by mutableStateOf(true)
        var clicks = 0
        lateinit var state: TopAppBarState
        composeRule.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = if (car) {
                    Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
                } else Configuration.UI_MODE_TYPE_NORMAL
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
            car = false
        }
        assertEquals(TopAppBarDefaults.LargeAppBarExpandedHeight, barHeight())
        composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit }
        assertEquals(TopAppBarDefaults.LargeAppBarCollapsedHeight, barHeight())
        composeRule.runOnIdle { car = true }
        assertEquals(48.dp, barHeight())
        composeRule.runOnIdle { state.heightOffset += 1f }
        assertEquals(49.dp, barHeight())
        composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit / 2 }
        assertEquals(72.dp, barHeight())
        composeRule.runOnIdle { car = false }
        composeRule.runOnIdle { assertEquals(0.5f, state.collapsedFraction, 0.01f) }
    }

    @Test
    @Config(sdk = [28, 35])
    fun `large text keeps the collapse ratio when the header height changes`() {
        var car by mutableStateOf(false)
        var shown by mutableStateOf(true)
        var title by mutableStateOf("Library")
        val heights = mutableListOf<Int>()
        lateinit var state: TopAppBarState
        composeRule.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = if (car) Configuration.UI_MODE_TYPE_CAR else Configuration.UI_MODE_TYPE_NORMAL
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

        fun switchTo(nextCar: Boolean, reopen: Boolean) {
            if (reopen) composeRule.runOnIdle { shown = false }
            composeRule.runOnIdle {
                heights.clear()
                car = nextCar
                shown = true
            }
        }

        // 单行标题只高过矮车机的标题行，两行标题连普通窗口的也放不下
        for (text in listOf("Library", "Library\nLibrary")) {
            composeRule.runOnIdle { title = text }
            for (fraction in listOf(1f, 0.5f, 0f)) {
                composeRule.runOnIdle { state.heightOffset = state.heightOffsetLimit * fraction }
                for (reopen in listOf(false, true)) for (nextCar in listOf(true, false)) {
                    switchTo(nextCar, reopen)
                    composeRule.runOnIdle {
                        val case = "$text at $fraction, car=$nextCar, reopen=$reopen, heights=$heights"
                        assertEquals(case, fraction, state.collapsedFraction, 0.01f)
                        // 高度只变一次，不会先露出标题再收回去
                        assertTrue(case, heights.size <= 1)
                    }
                }
            }
        }
    }
}
