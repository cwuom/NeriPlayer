package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.history.RecentRowRich
import moe.ouom.neriplayer.ui.screen.playlist.detail.PlaylistModernSongRow
import moe.ouom.neriplayer.ui.screen.server.ServerStationRow
import moe.ouom.neriplayer.ui.screen.tab.home.NeteaseDailySongRowFrame
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 每一种歌曲行放到这首歌时都要有底色，歌名也要换颜色 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h600dp-mdpi")
class PlayingSongRowsTest {
    @get:Rule
    val rule = createComposeRule()

    private val song = SongItem(7L, "Track", "Artist", "Album", 0L, 185_000L, null)
    private val colors = lightColorScheme(primary = Color(0xFF9C2F2F), background = Color.White)
    private var playing by mutableStateOf(false)

    @Before
    fun setUp() = LocalMediaHostAccess.bind(AndroidLocalMediaDownloads, AndroidLocalMediaCovers, CrashLogCleanup(ExceptionHandler::clearCrashLogs))

    @Test
    fun localPlaylist() = highlights { LocalRow(compact = false) }

    /** 标签和歌名同色，不留着原来的蓝色压在暖色底上 */
    @Test
    fun theReasonLabelTakesTheColorOfTheRow() {
        rule.setContent {
            MaterialTheme(colors) {
                PlaylistModernListItemSurface(null, false, current = playing) {
                    NeteaseDailySongRowFrame("Label", current = playing) { LocalRow(compact = false) }
                }
            }
        }
        assertEquals(colors.primary, textColor("Label"))

        playing = true
        assertEquals(titleColor(), textColor("Label"))
        assertNotEquals(colors.primary, textColor("Label"))
    }

    /** 勾选时歌名保留播放强调色，底色改为整行选中态，退出时两者都恢复 */
    @Test
    fun aTickedRowKeepsTheColorOfThePlayingSong() {
        var selecting by mutableStateOf(false)
        var ticked by mutableStateOf(false)
        playing = true
        rule.setContent {
            MaterialTheme(colors) {
                Box(Modifier.background(Color.White).testTag("row")) {
                    LocalRow(compact = false, selecting = selecting, ticked = ticked)
                }
            }
        }
        val playbackBackground = topEdge()
        val playbackTitle = titleColor()

        selecting = true
        ticked = true
        val selectedBackground = topEdge()
        assertEquals(playbackTitle, titleColor())
        assertNotEquals(playbackBackground, selectedBackground)
        assertNotEquals(Color.White, selectedBackground)
        assertEquals(selectedBackground, topEdge(x = 1))

        playing = false
        assertEquals(selectedBackground, topEdge())
        assertNotEquals(playbackTitle, titleColor())

        playing = true
        ticked = false
        assertEquals(Color.White, topEdge())
        selecting = false
        assertEquals(playbackBackground to playbackTitle, topEdge() to titleColor())
    }

    @Test
    fun wallpaperSelectionMarksThePlayingCoverWithoutMovingTheTitle() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val label = app.getString(CoreCommonR.string.player_now_playing)
        var wallpaper by mutableStateOf(false)
        playing = true
        rule.setContent {
            CompositionLocalProvider(LocalHasCustomBackground provides wallpaper) {
                MaterialTheme(colors) { LocalRow(compact = false, selecting = true, ticked = true) }
            }
        }
        val marker = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label))
        val title = rule.onNodeWithText(song.name, useUnmergedTree = true)
        marker.assertDoesNotExist()
        val bounds = title.fetchSemanticsNode().boundsInRoot
        wallpaper = true
        marker.assertExists()
        assertEquals(bounds, title.fetchSemanticsNode().boundsInRoot)
        playing = false
        marker.assertDoesNotExist()
    }

    @Test
    fun serverLibrary() = highlights { LocalRow(compact = true) }

    @Test
    fun netease() = highlights {
        PlaylistModernListItemSurface(null, false, current = playing) {
            SongRow(0, 1, song, playing, false, { false }, { _, _ -> }, true, false, false, {}, {}, {}, {}, {}, SnackbarHostState(), false)
        }
    }

    @Test
    fun youTubeMusic() = highlights {
        PlaylistModernListItemSurface(null, false, current = playing) {
            YouTubeMusicSongRow(0, 1, song, playing, false, false, { _, _ -> }, SnackbarHostState(), false, false, {}, {}, {}, {}, {}, {}, false)
        }
    }

    @Test
    fun bilibili() = highlights {
        PlaylistModernListItemSurface(null, false, current = playing) {
            VideoRow(
                1, BiliVideoItem(id = 7L, bvid = "BV1", title = "Track", uploader = "Artist", coverUrl = "", durationSec = 185), song, false, { _, _ -> }, playing, false,
                false, false, {}, {}, {}, {}, {}, SnackbarHostState(), false
            )
        }
    }

    @Test
    fun recentlyPlayed() = highlights { RecentRowRich(1, song, 0, false, false, playing, false, {}, {}, {}, {}, false) }

    @Test
    fun radioStation() = highlights { ServerStationRow(song, playing, playing = false) {} }

    @Composable
    private fun LocalRow(compact: Boolean, selecting: Boolean = false, ticked: Boolean = false) = PlaylistModernSongRow(
        song, 0, null, false, selecting, ticked, playing, false, false, 0, {}, {}, {}, compact = compact
    ) {}

    private fun highlights(row: @Composable () -> Unit) {
        rule.setContent {
            MaterialTheme(colors) {
                Box(Modifier.fillMaxWidth().background(Color.White).testTag("row")) { row() }
            }
        }
        val title = titleColor()
        assertEquals("a row that is not playing stays plain", Color.White, topEdge())

        playing = true
        assertNotEquals("the playing row is filled", Color.White, topEdge())
        assertNotEquals("the title stands out", title, titleColor())

        playing = false
        assertEquals("the row is plain again", Color.White, topEdge())
        assertEquals(title, titleColor())
    }

    /** 靠上避开封面和文字，左边缘能看出选中底色有没有被播放圆角截断 */
    private fun topEdge(x: Int? = null): Color {
        val pixels = rule.onNodeWithTag("row").captureToImage().toPixelMap()
        return pixels[x ?: (pixels.width / 2), 6]
    }

    private fun titleColor(): Color = textColor("Track")

    private fun textColor(text: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        rule.runOnIdle { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts) }
        return layouts.single().layoutInput.style.color
    }
}
