package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceType
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class NowPlayingModNameTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun nameStaysUntilTheNextSourceIsKnown() {
        val info = MutableStateFlow<PlaybackAudioInfo?>(PlaybackAudioInfo(PlaybackAudioSource.MOD, sourceName = "星尘音乐源"))
        val playback = mock(NowPlayingPlaybackSource::class.java)
        `when`(playback.currentPlaybackAudioInfoFlow).thenReturn(info)
        var source by mutableStateOf(PlaybackSourceType.MOD)
        var shown: String? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalNowPlayingPlaybackSource provides playback) { shown = nowPlayingModName(source) }
        }
        composeRule.waitForIdle()
        assertEquals("星尘音乐源", shown)

        info.value = null
        composeRule.waitForIdle()
        assertEquals("switching songs clears the info for a moment", "星尘音乐源", shown)

        info.value = PlaybackAudioInfo(PlaybackAudioSource.MOD, sourceName = "另一个")
        composeRule.waitForIdle()
        assertEquals("另一个", shown)

        source = PlaybackSourceType.NETEASE
        composeRule.waitForIdle()
        assertNull(shown)
    }
}
