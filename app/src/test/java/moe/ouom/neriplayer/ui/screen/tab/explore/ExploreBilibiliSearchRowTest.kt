package moe.ouom.neriplayer.ui.screen.tab.explore

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliSearchVideoMeta
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h1200dp")
class ExploreBilibiliSearchRowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads,
            covers = AndroidLocalMediaCovers,
            crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
        )
    }

    @Test
    fun `bilibili row renders highlighted title uploader stats duration and handles actions`() {
        var clicks = 0
        var plays = 0
        composeRule.setContent {
            MaterialTheme {
                BilibiliVideoSearchRow(
                    state = state(song(name = "发声高松灯&测试")),
                    biliMeta = BiliSearchVideoMeta(
                        titleHtml = """发声<em class="keyword">高松灯</em>&amp;测试""",
                        playCount = 42L,
                        danmakuCount = 7L
                    ),
                    actions = actions(onClick = { clicks++ }, onPlayNow = { plays++ })
                )
            }
        }

        composeRule.onNodeWithText("发声高松灯&测试").assertIsDisplayed()
        composeRule.onNodeWithText("测试UP主").assertIsDisplayed()
        composeRule.onNodeWithText("42").assertIsDisplayed()
        composeRule.onNodeWithText("7").assertIsDisplayed()
        composeRule.onNodeWithText("02:05").assertIsDisplayed()

        composeRule.onNodeWithText("发声高松灯&测试").performClick()
        assertEquals(1, clicks)

        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_more_actions))
            .performClick()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.search_result_play_keep_queue))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, plays)
    }

    @Test
    fun `a video without uploader counts duration or cover shows only its title`() {
        composeRule.setContent {
            MaterialTheme {
                BilibiliVideoSearchRow(
                    state = state(song(name = "纯享版现场", artist = " ", coverUrl = " ", durationMs = 0L), offlineMode = true),
                    biliMeta = BiliSearchVideoMeta(titleHtml = "纯享版现场", playCount = null, danmakuCount = -2L),
                    actions = actions()
                )
            }
        }

        composeRule.onNodeWithText("纯享版现场").assertIsDisplayed()
        listOf("UP", "00:00", "-2").forEach { composeRule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test
    fun `counts are read out as whole phrases`() {
        composeRule.setContent {
            MaterialTheme {
                ExploreSearchSongRow(BiliSearchVideoMeta(playCount = 42L, danmakuCount = 7L), state(song()), actions())
            }
        }

        listOf(CoreCommonR.string.playlist_meta_play_count to "42", CoreCommonR.string.bili_danmaku_count to "7").forEach { (phrase, count) ->
            composeRule.onNodeWithContentDescription(context.getString(phrase, count), useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the more button keeps a full touch target without stretching the row`() {
        composeRule.setContent {
            MaterialTheme {
                BilibiliVideoSearchRow(state(song()), BiliSearchVideoMeta(), actions())
            }
        }

        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_more_actions))
            .assertTouchWidthIsEqualTo(48.dp)
            .assertTouchHeightIsEqualTo(48.dp)
        composeRule.onNodeWithText("原始标题").assertHeightIsEqualTo(97.dp)
    }

    @Test
    fun `results without video details keep the song row layout`() {
        composeRule.setContent {
            MaterialTheme {
                ExploreSearchSongRow(biliMeta = null, state = state(song(name = "普通歌曲", artist = "歌手")), actions = actions())
            }
        }

        composeRule.onNodeWithText("普通歌曲").assertIsDisplayed()
        composeRule.onNodeWithText("歌手").assertIsDisplayed()
        composeRule.onNodeWithText("UP").assertDoesNotExist()
    }

    @Test
    fun `matched words are marked and entities decoded`() {
        val title = biliSearchTitle("前 高亮 & <后>", """前 <em class="keyword">高亮</em> &amp; &lt;后&gt;""", Color.Red)

        assertEquals("前 高亮 & <后>", title.text)
        assertEquals(listOf(AnnotatedString.Range(SpanStyle(color = Color.Red), 2, 4)), title.spanStyles)
        assertEquals(AnnotatedString("没有命中"), biliSearchTitle("没有命中", "没有命中", Color.Red))
    }

    @Test
    fun `a name changed by a mod wins over the original title`() {
        assertEquals(AnnotatedString("整理后的歌名"), biliSearchTitle("整理后的歌名", "【4K】<em>歌名</em>", Color.Red))
    }

    private fun song(
        name: String = "原始标题",
        artist: String = "测试UP主",
        coverUrl: String? = "https://i0.hdslb.com/bfs/archive/abc.jpg",
        durationMs: Long = 125_000L
    ) = SongItem(
        id = 1L,
        name = name,
        artist = artist,
        album = "",
        albumId = 0L,
        durationMs = durationMs,
        coverUrl = coverUrl
    )

    private fun state(song: SongItem, offlineMode: Boolean = false) = ExploreSongRowState(
        index = 1,
        song = song,
        isFavorite = false,
        favoriteActionEnabled = true,
        offlineMode = offlineMode
    )

    private fun actions(
        onClick: () -> Unit = {},
        onPlayNow: () -> Unit = {}
    ) = ExploreSongRowActions(
        onClick = onClick,
        onPlayNow = onPlayNow,
        onPlayNext = {},
        onAddToQueueEnd = {},
        onDownload = {},
        onToggleFavorite = {},
        onCopyInfo = {}
    )
}
