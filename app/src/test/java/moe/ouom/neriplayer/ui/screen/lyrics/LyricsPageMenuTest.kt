package moe.ouom.neriplayer.ui.screen.lyrics

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LoadedLyricsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LyricsPageMenuTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `the editor gets the loaded lyrics with their translation and phonetics`() {
        val original = listOf(LyricEntry("原文", 1_000L, 2_000L))
        val translation = listOf(LyricEntry("translation", 1_000L, 2_000L))
        val phonetic = listOf(LyricEntry("yuan wen", 1_000L, 2_000L))
        val quality = mutableStateOf(false)
        val comments = mutableStateOf(false)
        lateinit var menu: LyricsPageMenu
        composeRule.setContent {
            menu = rememberLyricsPageMenu(
                source = LoadedLyricsState(
                    null, null, null, original, translation, phonetic, original, translation, emptyList()
                ),
                hasTranslation = true,
                hasPhonetic = true,
                audioInfo = null,
                qualitySwitchShown = quality,
                commentSheetShown = comments,
                onEnterArtist = {},
                onEnterPlaylist = {}
            )
        }

        composeRule.runOnIdle {
            val content = menu.lyricContent()
            assertEquals(original, content.lyrics)
            assertEquals(translation, content.translatedLyrics)
            assertEquals(phonetic, content.romanizedLyrics)
            menu.onShowQualitySwitch()
            menu.onOpenComments()
            assertTrue(quality.value && comments.value)
        }
    }
}
