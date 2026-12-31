package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.ui.onboarding.NoThermalPowerManager
import moe.ouom.neriplayer.ui.onboarding.StartupPreviewPlaybackSource
import moe.ouom.neriplayer.ui.onboarding.buildStartupPreviewLyrics
import moe.ouom.neriplayer.ui.playback.visual.AppNowPlayingOverlay
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayBackground
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayCover
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingOverlayTheme
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 整个播放页：点本地歌曲的歌手名 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi", shadows = [NoThermalPowerManager::class])
class NowPlayingLocalArtistPageTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val solo = localSong(1L, "独唱", "林野")
    private val duet = localSong(2L, "合唱", "林野 / 苏晴")
    private val stranger = localSong(3L, "外来", "陌生人")
    private val demo = StartupPreviewPlaybackSource(solo, buildStartupPreviewLyrics(listOf("a", "b", "c")))
    private val source = object : NowPlayingPlaybackSource by demo {
        override val playlistsFlow: StateFlow<List<LocalPlaylist>> =
            MutableStateFlow(listOf(LocalPlaylist(id = 1L, name = "Local", songs = mutableListOf(solo, duet))))
    }
    private val entered = mutableListOf<String>()
    private var closed = 0

    @Test
    fun aSingleArtistOpensAndClosesThePlayer() {
        render(solo)
        tapArtist("林野")
        until("the artist page opens") { entered.isNotEmpty() }
        assertEquals(listOf("林野"), entered)
        assertEquals(1, closed)
    }

    @Test
    fun severalArtistsAreOfferedAndTheChosenOneOpens() {
        render(duet)
        tapArtist("林野 / 苏晴")
        until("the picker opens") { offered("苏晴") }
        assertTrue("nothing opens before a choice", entered.isEmpty() && closed == 0)
        rule.onNode(hasText("苏晴") and hasClickAction()).performClick()
        until("the artist page opens") { entered.isNotEmpty() }
        assertEquals(listOf("苏晴"), entered)
        assertEquals(1, closed)
    }

    @Test
    fun theNextSongTakesThePickerAway() {
        render(duet)
        tapArtist("林野 / 苏晴")
        until("the picker opens") { offered("苏晴") }
        rule.runOnIdle { demo.updateSong(solo) }
        until("the picker closes") { !offered("苏晴") }
        assertTrue(entered.isEmpty() && closed == 0)
    }

    @Test
    fun anArtistMissingFromTheLibraryIsExplained() {
        render(stranger)
        tapArtist("陌生人")
        val message = ApplicationProvider.getApplicationContext<Application>().getString(CoreCommonR.string.local_artist_not_available)
        until("the notice shows") { rule.onAllNodes(hasText(message), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("the player stays open", entered.isEmpty() && closed == 0)
    }

    private fun render(song: SongItem) {
        demo.updateSong(song)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppNowPlayingOverlay(
                shown = { true },
                cover = NowPlayingOverlayCover(null, "song", song, 0),
                queueFlow = source.currentQueueFlow,
                theme = NowPlayingOverlayTheme(false, null, "6750A4", PaletteStyle.TonalSpot, ColorSpec.SpecVersion.SPEC_2021),
                background = NowPlayingOverlayBackground(false, 0f, 0f, false, false),
                onVisibilityChanged = {}, onClose = {}
            ) {
                CompositionLocalProvider(
                    LocalNowPlayingPlaybackSource provides source,
                    LocalLocalArtistNavigator provides { entered += it }
                ) {
                    NowPlayingScreen(
                        onNavigateUp = { closed++ }, showLyricsScreen = { false }, onShowLyricsScreenChange = {},
                        onEnterAlbum = {}, lyricBlurEnabled = false, lyricBlurAmount = 0f, lyricFontScales = LyricFontScales(1f, 1f, 1f, 1f),
                        onLyricFontScaleChange = { _, _ -> }, advancedLyricsEnabled = false, showCoverSourceBadge = false, showLyricTranslation = false
                    )
                }
            }
        }
        settle()
    }

    private fun tapArtist(name: String) {
        rule.onNodeWithText(name).performClick()
        settle()
    }

    private fun offered(artist: String) = rule.onAllNodes(hasText(artist) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()

    private fun settle() = repeat(4) {
        rule.mainClock.advanceTimeBy(500)
        rule.runOnIdle { }
    }

    /** 歌手在后台线程里归类，测试时钟管不到它 */
    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + WAIT_NANOS
        while (!condition()) {
            assertTrue(what, System.nanoTime() < deadline)
            Thread.sleep(10)
            rule.mainClock.advanceTimeBy(100)
            rule.runOnIdle { }
        }
    }

    private fun localSong(id: Long, name: String, artist: String) = SongItem(
        id = id, name = name, artist = artist, album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, albumId = 0L,
        durationMs = 180_000L + id, coverUrl = null, mediaUri = "/music/$id.mp3", localFilePath = "/music/$id.mp3", channelId = "local"
    )

    private companion object {
        const val WAIT_NANOS = 20_000_000_000L
    }
}
