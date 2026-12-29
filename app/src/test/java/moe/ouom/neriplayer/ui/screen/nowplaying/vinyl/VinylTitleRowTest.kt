package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTrackIdentityLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.resolveNowPlayingTrackIdentityPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VinylTitleRowTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var title by mutableStateOf("Paper Moon Avenue")
    private var artist by mutableStateOf("The Quiet Hours")

    private fun height(tag: String): Int {
        rule.waitForIdle()
        return rule.onNodeWithTag(tag).fetchSemanticsNode().size.height
    }

    /** 中文的一行比拉丁字母的高，换到中文歌时唱片不能跟着跳一下 */
    @Test
    fun theRowIsAsTallForEveryScript() {
        rule.setContent {
            val text = resolveNowPlayingTrackIdentityPresentation(NowPlayingTrackIdentityLayout.LargeCover, MaterialTheme.typography)
            Column(Modifier.testTag("row")) {
                VinylTitleRow(NowPlayingTrackIdentityLayout.LargeCover, 8.dp, { Box(Modifier.size(40.dp)) }) {
                    Column(Modifier.testTag("text")) {
                        Text(title, style = text.titleStyle)
                        Text(artist, style = text.artistStyle)
                    }
                }
            }
        }
        val row = height("row")
        val latin = height("text")
        title = "长夜与灯"
        artist = "北岸"
        assertTrue("the text itself is taller", height("text") > latin)
        assertEquals(row, height("row"))
    }
}
