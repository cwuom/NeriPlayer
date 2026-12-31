package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.artwork.CoverArtColorSample
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistDetailPalette
import moe.ouom.neriplayer.ui.screen.playlist.reorder.LocalPlaylistDragHandle
import moe.ouom.neriplayer.ui.screen.playlist.reorder.rememberLocalPlaylistReorderState
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import moe.ouom.neriplayer.ui.theme.LocalPaletteClock
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.util.media.CoverArtColorCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h600dp-mdpi")
class PlaylistDetailPaletteTest {
    @get:Rule val rule = createComposeRule()

    @Test fun darkCleanSelection() = checkColors(UiStyle.Clean, dark = true)

    @Test fun lightMaterialSelection() = checkColors(UiStyle.Material, dark = false)

    @Test
    fun themeFadeKeepsThePlayingRowTargetSeparateFromTheButtonColor() {
        rule.mainClock.autoAdvance = false
        var seed by mutableStateOf("BB607D")
        var shown = Color.Unspecified
        var target = Color.Unspecified
        lateinit var hero: PlaylistHeroVisualColors
        rule.setContent {
            CompositionLocalProvider(LocalPaletteClock provides { 0L }) {
                NeriTheme(false, true, false, seed) {
                    val current = MaterialTheme.colorScheme.primary
                    val destination = LocalNeriTargetColorScheme.current.primary
                    PlaylistDetailPalette(null, offlineMode = true, selecting = true) {
                        val colors = checkNotNull(LocalPlaylistHeroVisualColors.current)
                        SideEffect {
                            shown = current
                            target = destination
                            hero = colors
                        }
                    }
                }
            }
        }
        val initial = rule.runOnIdle { shown }
        rule.runOnIdle { seed = "108879" }
        repeat(12) {
            rule.waitForIdle()
            rule.mainClock.advanceTimeByFrame()
        }
        rule.runOnIdle {
            assertNotEquals(initial, shown)
            assertNotEquals(target, shown)
            assertEquals(shown, hero.readableAccent)
            assertEquals(target, hero.readableAccentTarget)
        }
        rule.mainClock.autoAdvance = true
        rule.runOnIdle { assertEquals(target, hero.readableAccent) }
    }

    private fun checkColors(style: UiStyle, dark: Boolean) {
        val cover = "file:///playlist-palette-$style.png"
        runTest {
            CoverArtColorCache.loadDeduplicated(cover) { CoverArtColorSample("108879", 0xFF108879.toInt()) }
        }
        var url by mutableStateOf<String?>(null)
        var selecting by mutableStateOf(true)
        lateinit var scheme: ColorScheme
        var theme = Color.Unspecified
        var play = Color.Unspecified
        var title = Color.Unspecified
        rule.setContent {
            NeriTheme(false, dark, false, "BB607D", uiStyle = style, animateColors = false) {
                val base = MaterialTheme.colorScheme
                PlaylistDetailPalette(url, offlineMode = true, selecting = selecting) {
                    val current = MaterialTheme.colorScheme
                    val button = playlistReadableAccentColor()
                    val song = playlistSongTitleColor(true)
                    SideEffect {
                        theme = base.primary
                        scheme = current
                        play = button
                        title = song
                    }
                    Box(Modifier.background(current.background).testTag("handle")) {
                        CompositionLocalProvider(LocalContentColor provides current.background) {
                            LocalPlaylistDragHandle(rememberLocalPlaylistReorderState({ _, _ -> }), "song")
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(theme, play)
        assertEquals(theme, scheme.primary)
        checkHandleContrast()
        url = cover
        rule.waitForIdle()
        assertNotEquals(theme, play)
        assertEquals(play, title)
        assertEquals(play, scheme.primary)
        assertTrue(ColorUtils.calculateContrast(scheme.onPrimary.toArgb(), play.toArgb()) >= 4.5)
        selecting = false
        rule.waitForIdle()
        assertEquals(theme, scheme.primary)
        assertNotEquals(theme, play)
        url = null
        rule.waitForIdle()
        assertEquals(theme, play)
    }

    private fun checkHandleContrast() {
        val pixels = rule.onNodeWithTag("handle").captureToImage().toPixelMap()
        val background = pixels[0, 0].toArgb()
        val best = (0 until pixels.height).maxOf { y ->
            ColorUtils.calculateContrast(pixels[pixels.width / 2, y].toArgb(), background)
        }
        assertTrue("drag handle contrast was $best", best >= 3.0)
    }
}
