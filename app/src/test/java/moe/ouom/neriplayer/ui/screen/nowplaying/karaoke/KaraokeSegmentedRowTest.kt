package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 一行 300 × 48，三格各 100 宽，1 dp 就是 1 像素。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w300dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KaraokeSegmentedRowTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun draw(style: UiStyle, dark: Boolean, pressed: Boolean = false): Bitmap {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = dark, dynamicColor = false, seedColorHex = "3B6FE0", uiStyle = style, animateColors = false) {
                CompositionLocalProvider(LocalIndication provides if (pressed) SolidPress else LocalIndication.current) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                        KaraokeSegmentedRow(listOf("", "", ""), 0, MaterialTheme.colorScheme.surfaceContainerHighest, {})
                    }
                }
            }
        }
        rule.waitForIdle()
        return rule.runOnUiThread {
            val view = rule.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
    }

    private fun assertChoiceStandsOut(dark: Boolean) {
        val row = draw(UiStyle.Material, dark)
        val contrast = ColorUtils.calculateContrast(row.getPixel(50, 24), row.getPixel(150, 24))
        assertTrue("dark $dark: $contrast", contrast >= 3.0)
    }

    @Test
    fun `the chosen segment stands out in the light material style`() = assertChoiceStandsOut(dark = false)

    @Test
    fun `the chosen segment stands out in the dark material style`() = assertChoiceStandsOut(dark = true)

    @Test
    fun `the press mask has the size and corners of the thumb`() {
        val row = draw(UiStyle.Material, dark = false, pressed = true)
        val mask = Color.Red.toArgb()
        assertEquals(mask, row.getPixel(150, 24))
        listOf(100 to 24, 102 to 24, 197 to 24, 105 to 5, 194 to 42, 150 to 2, 150 to 46).forEach { (x, y) ->
            assertNotEquals("$x,$y", mask, row.getPixel(x, y))
        }
    }
}

private object SolidPress : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = object : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() = drawRect(Color.Red)
    }

    override fun equals(other: Any?) = other === this
    override fun hashCode() = 0
}
