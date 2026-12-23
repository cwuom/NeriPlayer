package moe.ouom.neriplayer.ui.onboarding

import android.app.Application
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.LocalNeriDesign
import moe.ouom.neriplayer.ui.theme.neriDesignTokensFor
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [32], application = Application::class)
class StartupOnboardingColorsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private data class Inks(val card: Color, val option: Color, val selected: Color, val unselected: Color)

    @Test
    fun `light Material cards are white`() {
        val scheme = lightColorScheme()
        val inks = inks(scheme, UiStyle.Material)

        assertEquals(scheme.surfaceContainerLowest, inks.card)
        assertEquals(scheme.surfaceContainerLowest, inks.option)
    }

    @Test
    fun `dark Material keeps its raised cards and pairs selected text with the container`() {
        val scheme = darkColorScheme()
        val inks = inks(scheme, UiStyle.Material)

        assertEquals(scheme.surfaceContainerHigh, inks.card)
        assertEquals(scheme.surfaceContainerLow, inks.option)
        assertEquals(scheme.onSecondaryContainer, inks.selected)
        assertEquals(Color.Red, inks.unselected)
    }

    @Test
    fun `Clean keeps its own card and text colors`() {
        val scheme = lightColorScheme()
        val inks = inks(scheme, UiStyle.Clean)

        assertEquals(scheme.surfaceContainerHigh, inks.card)
        assertEquals(Color.Red, inks.selected)
    }

    private fun inks(scheme: ColorScheme, style: UiStyle): Inks {
        lateinit var inks: Inks
        composeRule.setContent {
            CompositionLocalProvider(LocalNeriDesign provides neriDesignTokensFor(style)) {
                MaterialTheme(colorScheme = scheme) {
                    inks = Inks(
                        card = onboardingCardColor(),
                        option = onboardingOptionColor(),
                        selected = startupSelectedInk(selected = true, otherwise = Color.Red),
                        unselected = startupSelectedInk(selected = false, otherwise = Color.Red)
                    )
                }
            }
        }
        composeRule.waitForIdle()
        return inks
    }
}
