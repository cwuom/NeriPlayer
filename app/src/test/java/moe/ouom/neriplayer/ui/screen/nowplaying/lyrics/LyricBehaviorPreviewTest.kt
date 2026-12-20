package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.lyrics.LyricsSecondaryLineMode
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp")
class LyricBehaviorPreviewTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val position = MutableStateFlow(1_500L)
    private val playback = mock(NowPlayingPlaybackSource::class.java).also {
        `when`(it.playbackPositionFlow).thenReturn(position)
        `when`(it.isPlayingFlow).thenReturn(MutableStateFlow(false))
        `when`(it.playbackSoundStateFlow).thenReturn(MutableStateFlow(PlaybackSoundState()))
    }
    private val lyrics = buildNowPlayingFastLyricsState(
        rawLyrics = "[00:01.00]晴天\n[00:03.00]花海\n[00:06.50]故事的小黄花 $LONG_LINE",
        rawTranslatedLyrics = "[00:01.00]sunny\n[00:03.00]flowers",
        rawPhoneticLyrics = "[00:01.00]qing tian\n[00:03.00]hua hai"
    )
    private var shown by mutableStateOf(lyrics)
    private var mode by mutableStateOf(LyricsSecondaryLineMode.TRANSLATION)
    private var extra by mutableLongStateOf(0L)

    @Test
    fun `each line brings its translation and romanization`() {
        val lines = previewLines(lyrics)

        assertEquals(listOf("sunny", "flowers", null), lines.map { it.secondary(LyricsSecondaryLineMode.TRANSLATION) })
        assertEquals(listOf("qing tian", "hua hai", null), lines.map { it.secondary(LyricsSecondaryLineMode.PHONETIC) })
        assertEquals(listOf(null, null, null), lines.map { it.secondary(LyricsSecondaryLineMode.NONE) })
        val gap = LyricEntry(" ", 2_000L, 2_500L)
        assertEquals(lines, previewLines(lyrics.copy(lyrics = listOf(lyrics.lyrics[0], gap) + lyrics.lyrics.drop(1))))
        assertTrue(previewLines(lyrics.copy(lyrics = lyrics.lyrics.map { it.copy(startTimeMs = 0L) })).isEmpty())
    }

    @Test
    fun `the second line follows the switches`() {
        showPreview()
        assertShown("晴天", "sunny")
        assertHidden("qing tian")

        mode = LyricsSecondaryLineMode.PHONETIC
        assertShown("晴天", "qing tian")
        assertHidden("sunny")

        mode = LyricsSecondaryLineMode.NONE
        assertShown("晴天")
        assertHidden("sunny", "qing tian")
    }

    @Test
    fun `playback and the offset both move to the line being sung`() {
        showPreview()
        val height = previewHeight()
        position.value = 3_500L
        assertShown("花海", "flowers")
        assertHidden("晴天")

        extra = -1_000L
        assertShown("晴天")
        extra = 4_000L
        assertShown("故事的小黄花 $LONG_LINE")
        // 长句不会把下面的控件推开
        assertEquals(height, previewHeight())
    }

    @Test
    fun `without usable times there is no preview`() {
        showPreview()
        shown = lyrics.copy(lyrics = emptyList())
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PREVIEW).assertDoesNotExist()

        shown = lyrics
        composeRule.waitForIdle()
        assertShown("晴天")
    }

    private fun previewHeight() = composeRule.onNodeWithTag(PREVIEW).getUnclippedBoundsInRoot().let { it.bottom - it.top }

    private fun assertShown(vararg texts: String) {
        composeRule.waitForIdle()
        // 主歌词画两层：没唱到的和唱过的
        texts.forEachIndexed { index, text ->
            composeRule.onAllNodesWithText(text, useUnmergedTree = true).assertCountEquals(if (index == 0) 2 else 1)
        }
    }

    private fun assertHidden(vararg texts: String) {
        composeRule.waitForIdle()
        texts.forEach { composeRule.onAllNodesWithText(it, useUnmergedTree = true).assertCountEquals(0) }
    }

    private fun showPreview() {
        val alignment = NowPlayingWordAlignment(null, lyrics.lyrics, { 0L }) { null }
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = true, dynamicColor = false, seedColorHex = "885522",
                uiStyle = UiStyle.Clean, animateColors = false
            ) {
                CompositionLocalProvider(LocalNowPlayingPlaybackSource provides playback) {
                    Column { LyricBehaviorPreview(ShownLyrics(shown, 0L, alignment), extra, mode) }
                }
            }
        }
    }

    private companion object {
        const val PREVIEW = "lyricBehaviorPreview"
        const val LONG_LINE = "I pray for a heart that is crystal clear and tears that never dry, and the courage to believe again, " +
            "and then one more line that is much too long for the space it has been given here"
    }
}
