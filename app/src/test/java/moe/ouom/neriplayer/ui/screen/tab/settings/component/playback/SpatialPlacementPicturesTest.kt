package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.player.spatial.SpatialModelState
import moe.ouom.neriplayer.core.player.spatial.SpatialSong
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialWay
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 摆位图在两种外观、几种摆法下各留一张 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-w400dp-h1100dp-port-xhdpi")
class SpatialPlacementPicturesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `the usual places are drawn for comparison`() = draw("usual", SpatialTaste(), dark = false)

    /** 鼓到身后、乐器收到前面，响度也各不相同 */
    @Test
    fun `moved sounds are drawn for comparison`() =
        draw("moved", SpatialTaste(voice = 4f, drums = -5f, bass = 6f, others = 3f, behind = 0.5f, drumsBehind = 1f), dark = true, style = UiStyle.Material)

    @Test
    fun `two plain channels are drawn for comparison`() = draw("plain", SpatialTaste(way = SpatialWay.PLAIN), dark = false)

    @Test
    @Config(qualifiers = "de-w360dp-h1400dp-port-xhdpi", fontScale = 1.3f)
    fun `long words on a small phone are drawn for comparison`() = draw("long-words", SpatialTaste(), dark = false)

    private fun draw(name: String, taste: SpatialTaste, dark: Boolean, style: UiStyle = UiStyle.Clean) {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = dark, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = style, animateColors = false) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
                        SpatialPlacementContent(taste, SpatialReach(SpatialSong.PLACED, SpatialModelState.READY), "OPPO Enco X3", {}) {}
                    }
                }
            }
        }
        rule.onNodeWithTag(SPATIAL_STAGE_TAG).assertIsDisplayed()
        rule.runOnUiThread { PagePictures.save("spatial-placement-$name", rule.activity.window.decorView) }
    }
}
