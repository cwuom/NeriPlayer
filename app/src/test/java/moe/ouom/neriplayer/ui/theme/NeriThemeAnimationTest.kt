package moe.ouom.neriplayer.ui.theme

import android.app.Application
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NeriThemeAnimationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `a stable theme reuses the palette on entry and after a seed change`() {
        var seed by mutableStateOf("A83110")
        lateinit var shown: ColorScheme
        lateinit var target: ColorScheme
        composeRule.setContent {
            NeriTheme(false, true, false, seed) {
                val current = MaterialTheme.colorScheme
                val destination = LocalNeriTargetColorScheme.current
                SideEffect {
                    shown = current
                    target = destination
                }
            }
        }
        composeRule.runOnIdle {
            assertSame(target, shown)
            seed = "005BB5"
        }
        composeRule.runOnIdle { assertSame(target, shown) }
    }

    @Test
    fun `interrupted cover colors step along the 420ms tween and settle on the target`() {
        composeRule.mainClock.autoAdvance = false
        var seed by mutableStateOf("A83110")
        var shown = emptyList<Color>()
        var target = emptyList<Color>()
        composeRule.setContent {
            OnClock({ 0L }) {
                NeriTheme(false, true, false, seed) {
                    val actual = MaterialTheme.colorScheme.roles()
                    val destination = LocalNeriTargetColorScheme.current.roles()
                    SideEffect {
                        shown = actual
                        target = destination
                    }
                }
            }
        }
        val initial = composeRule.runOnIdle { shown }
        composeRule.runOnIdle { seed = "005BB5" }
        var steps = 0
        var previous = initial
        var interrupted = initial
        repeat(46) { index ->
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.runOnIdle {
                assertEquals(48, shown.size)
                if (shown != previous) steps++
                previous = shown
                if (index == 15) {
                    assertNotEquals(initial, shown)
                    assertNotEquals(target, shown)
                    interrupted = shown
                    seed = "00AA58"
                }
                // 换目标色时从已经显示的颜色接着走，不会跳回去
                if (index == 16) assertEquals(interrupted, shown)
            }
        }
        composeRule.runOnIdle { assertEquals(target, shown) }
        // 逐帧更新会是 40 多次；每一次都要重组整棵界面
        assertTrue("theme recomposed $steps times", steps in 8..16)
    }

    @Test
    fun `a covered theme jumps straight to the new palette`() {
        composeRule.mainClock.autoAdvance = false
        var seed by mutableStateOf("A83110")
        var covered by mutableStateOf(true)
        val shown = mutableListOf<ColorScheme>()
        lateinit var target: ColorScheme
        composeRule.setContent {
            OnClock({ 0L }) {
                NeriTheme(false, true, false, seed, colorsHidden = { covered }) {
                    val current = MaterialTheme.colorScheme
                    val destination = LocalNeriTargetColorScheme.current
                    SideEffect {
                        if (shown.lastOrNull() !== current) shown += current
                        target = destination
                    }
                }
            }
        }
        composeRule.runOnIdle { seed = "005BB5" }
        runFrames(30)
        composeRule.runOnIdle {
            assertSame(target, shown.last())
            assertEquals("no steps in between", 2, shown.size)
            covered = false
        }
        // 露出来以后只是换了可见状态，颜色不能重新跑一遍
        runFrames(30)
        composeRule.runOnIdle {
            assertEquals(2, shown.size)
            seed = "00AA58"
        }
        runFrames(40)
        composeRule.runOnIdle {
            assertSame(target, shown.last())
            assertTrue(shown.size > 4)
        }
    }

    @Test
    fun `a phone that recomposes too slowly switches the palette in one go`() {
        composeRule.mainClock.autoAdvance = false
        var seed by mutableStateOf("A83110")
        var now = 0L
        val shown = mutableListOf<ColorScheme>()
        lateinit var target: ColorScheme
        composeRule.setContent {
            // 每看一次表就过去 20 ms，相当于每次换色都要重算这么久
            OnClock({ now += 20_000_000L; now }) {
                NeriTheme(false, true, false, seed) {
                    val current = MaterialTheme.colorScheme
                    val destination = LocalNeriTargetColorScheme.current
                    SideEffect {
                        if (shown.lastOrNull() !== current) shown += current
                        target = destination
                    }
                }
            }
        }
        composeRule.runOnIdle { seed = "005BB5" }
        runFrames(40)
        composeRule.runOnIdle {
            assertSame(target, shown.last())
            assertTrue("finding out takes one step, not ${shown.size - 1}", shown.size <= 3)
            shown.clear()
            seed = "00AA58"
        }
        runFrames(40)
        composeRule.runOnIdle {
            assertSame(target, shown.last())
            assertEquals("the next song costs a single recomposition", 1, shown.size)
        }
    }

    @Test
    fun `a phone that recomposes too slowly still fades between light and dark`() {
        composeRule.mainClock.autoAdvance = false
        var seed by mutableStateOf("A83110")
        var dark by mutableStateOf(false)
        var now = 0L
        val shown = mutableListOf<ColorScheme>()
        lateinit var target: ColorScheme
        composeRule.setContent {
            OnClock({ now += 20_000_000L; now }) {
                NeriTheme(false, dark, false, seed) {
                    val current = MaterialTheme.colorScheme
                    val destination = LocalNeriTargetColorScheme.current
                    SideEffect {
                        if (shown.lastOrNull() !== current) shown += current
                        target = destination
                    }
                }
            }
        }
        for (next in listOf("005BB5", "00AA58")) {
            composeRule.runOnIdle { seed = next }
            runFrames(40)
        }
        for (next in listOf(true, false)) {
            composeRule.runOnIdle {
                shown.clear()
                dark = next
            }
            runFrames(40)
            composeRule.runOnIdle {
                assertSame(target, shown.last())
                assertTrue("dark=$next took ${shown.size} steps", shown.size > 4)
            }
        }
    }

    @Test
    fun `cover colors that arrive during a light to dark fade do not cut it short on a slow phone`() {
        composeRule.mainClock.autoAdvance = false
        var seed by mutableStateOf("A83110")
        var dark by mutableStateOf(false)
        var now = 0L
        val shown = mutableListOf<ColorScheme>()
        lateinit var target: ColorScheme
        composeRule.setContent {
            OnClock({ now += 20_000_000L; now }) {
                NeriTheme(false, dark, false, seed) {
                    val current = MaterialTheme.colorScheme
                    val destination = LocalNeriTargetColorScheme.current
                    SideEffect {
                        if (shown.lastOrNull() !== current) shown += current
                        target = destination
                    }
                }
            }
        }
        for (next in listOf("005BB5", "00AA58")) {
            composeRule.runOnIdle { seed = next }
            runFrames(40)
        }
        composeRule.runOnIdle { dark = true }
        runFrames(12)
        composeRule.runOnIdle {
            assertNotSame("the fade is still running", target, shown.last())
            shown.clear()
            seed = "A83110"
        }
        runFrames(40)
        composeRule.runOnIdle {
            assertSame(target, shown.last())
            assertTrue("the rest of the fade took ${shown.size} steps", shown.size > 4)
            shown.clear()
            seed = "005BB5"
        }
        runFrames(40)
        composeRule.runOnIdle {
            assertSame(target, shown.last())
            assertEquals("once it is over a song costs a single recomposition again", 1, shown.size)
        }
    }

    @Composable
    private fun OnClock(nanoTime: () -> Long, content: @Composable () -> Unit) {
        val clock = remember { nanoTime }
        CompositionLocalProvider(LocalPaletteClock provides clock, content = content)
    }

    private fun runFrames(count: Int) = repeat(count) {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeByFrame()
    }

    private fun ColorScheme.roles() = listOf(
        primary, onPrimary, primaryContainer, onPrimaryContainer, inversePrimary, secondary, onSecondary,
        secondaryContainer, onSecondaryContainer, tertiary, onTertiary, tertiaryContainer, onTertiaryContainer,
        background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant, surfaceTint,
        inverseSurface, inverseOnSurface, error, onError, errorContainer, onErrorContainer, outline,
        outlineVariant, scrim, surfaceBright, surfaceDim, surfaceContainer, surfaceContainerHigh,
        surfaceContainerHighest, surfaceContainerLow, surfaceContainerLowest, primaryFixed, primaryFixedDim,
        onPrimaryFixed, onPrimaryFixedVariant, secondaryFixed, secondaryFixedDim, onSecondaryFixed,
        onSecondaryFixedVariant, tertiaryFixed, tertiaryFixedDim, onTertiaryFixed, onTertiaryFixedVariant
    )
}
