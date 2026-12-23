package moe.ouom.neriplayer.ui.screen.tab.explore

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
                    state = state(song()),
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
    fun `bilibili row falls back to song identity and placeholder without metadata or cover`() {
        composeRule.setContent {
            MaterialTheme {
                ExploreSearchSongRow(
                    isBilibili = true,
                    biliMeta = null,
                    state = state(song(name = "纯享版现场", artist = " ", coverUrl = null, durationMs = 0L)),
                    actions = actions()
                )
            }
        }

        composeRule.onNodeWithText("纯享版现场").assertIsDisplayed()
        composeRule.onNodeWithText("UP").assertDoesNotExist()
        composeRule.onNodeWithText("00:00").assertDoesNotExist()
    }

    @Test
    fun `bilibili row hides absent counters and accepts offline placeholder`() {
        composeRule.setContent {
            MaterialTheme {
                BilibiliVideoSearchRow(
                    state = state(
                        song(name = "离线视频", artist = " ", coverUrl = "   ", durationMs = 0L),
                        offlineMode = true
                    ),
                    biliMeta = BiliSearchVideoMeta(playCount = -1L, danmakuCount = -2L),
                    actions = actions()
                )
            }
        }

        composeRule.onNodeWithText("离线视频").assertIsDisplayed()
        composeRule.onNodeWithText("-1").assertDoesNotExist()
        composeRule.onNodeWithText("-2").assertDoesNotExist()
    }

    @Test
    fun `non bilibili search result keeps the song row layout`() {
        composeRule.setContent {
            MaterialTheme {
                ExploreSearchSongRow(
                    isBilibili = false,
                    biliMeta = null,
                    state = state(song(name = "普通歌曲", artist = "歌手")),
                    actions = actions()
                )
            }
        }

        composeRule.onNodeWithText("普通歌曲").assertIsDisplayed()
        composeRule.onNodeWithText("歌手").assertIsDisplayed()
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
