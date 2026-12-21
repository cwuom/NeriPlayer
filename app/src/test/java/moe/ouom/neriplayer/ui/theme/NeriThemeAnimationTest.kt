package moe.ouom.neriplayer.ui.theme

import android.app.Application
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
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
    fun `interrupted cover colors follow the original 420ms tween on every frame`() {
        composeRule.mainClock.autoAdvance = false
        var seed by mutableStateOf("A83110")
        var reference = emptyList<Color>()
        var shown = emptyList<Color>()
        var target = emptyList<Color>()
        composeRule.setContent {
            NeriTheme(false, true, false, seed) {
                val actual = MaterialTheme.colorScheme.roles()
                val destination = LocalNeriTargetColorScheme.current.roles()
                val frame = destination.map { color ->
                    animateColorAsState(
                        color, tween(420, easing = FastOutSlowInEasing), label = "reference"
                    ).value
                }
                SideEffect {
                    shown = actual
                    target = destination
                    reference = frame
                }
            }
        }
        val initial = composeRule.runOnIdle { shown }
        composeRule.runOnIdle { seed = "005BB5" }
        repeat(46) { index ->
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.runOnIdle {
                assertEquals(48, shown.size)
                reference.forEachIndexed { role, color ->
                    assertEquals("frame $index role $role", color, shown[role])
                }
                if (index == 10) {
                    assertNotEquals(initial, shown)
                    assertNotEquals(target, shown)
                    seed = "00AA58"
                }
            }
        }
        composeRule.runOnIdle { assertEquals(target, shown) }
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
