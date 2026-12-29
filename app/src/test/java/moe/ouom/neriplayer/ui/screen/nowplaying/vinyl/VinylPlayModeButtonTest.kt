package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingModes
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class VinylPlayModeButtonTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private val source = object : NowPlayingPlaybackSource by PlayerManagerNowPlayingPlaybackSource {
        override fun setModes(repeatMode: Int?, shuffleEnabled: Boolean?) { calls += "shuffle $shuffleEnabled, repeat $repeatMode" }
        override fun setHeartbeatEnabled(enabled: Boolean) { calls += "heartbeat $enabled" }
    }

    private fun press(roomActive: Boolean, shuffled: Boolean = true): List<String> {
        val modes = NowPlayingModes(Player.REPEAT_MODE_ALL, shuffleEnabled = shuffled, heartbeatEnabled = false, heartbeatAvailable = true)
        rule.setContent { MaterialTheme { VinylPlayModeButton(source, modes, 48.dp, 24.dp, roomActive) } }
        rule.onNodeWithTag("nowPlayingPlayModeButton").performClick()
        rule.waitForIdle()
        return calls
    }

    @Test
    fun heartbeatComesAfterShuffle() = assertEquals(listOf("shuffle false, repeat null", "heartbeat true"), press(roomActive = false))

    /** 房间会拒绝心动模式，停在那里就再也按不到顺序播放 */
    @Test
    fun aRoomGoesStraightToPlayingInOrder() = assertEquals(listOf("shuffle false, repeat 0"), press(roomActive = true))

    @Test
    fun aRoomHearsAboutBothHalvesOfTheMode() = assertEquals(listOf("shuffle false, repeat 1"), press(roomActive = true, shuffled = false))
}
