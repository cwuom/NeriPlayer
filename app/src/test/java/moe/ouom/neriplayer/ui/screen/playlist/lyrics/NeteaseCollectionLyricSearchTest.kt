package moe.ouom.neriplayer.ui.screen.playlist.lyrics

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionDetailUiState
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.testing.emptyPlayHistory
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.playlist.DetailScreen
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 在真实的歌单页面里搜歌词，和从歌词结果定位到一首歌 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class, qualifiers = "w430dp-h920dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NeteaseCollectionLyricSearchTest {
    @get:Rule val compose = createComposeRule()
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val played = mutableListOf<Pair<Int, Long>>()

    @Before
    fun startContainer() {
        startTestContainer(application)
        emptyPlayHistory()
    }

    @After
    fun clearHistory() {
        emptyPlayHistory()
    }

    @Test
    fun `a line of lyrics finds the song and the whole playlist is played from it`() {
        val tracks = listOf(song(1L, "Alpha"), song(2L, "Beta", "Paper boats drift past the morning"), song(3L, "Gamma"))
        show(tracks)
        compose.onNodeWithContentDescription(string(CoreCommonR.string.cd_search_songs)).performClick()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("drift past")

        compose.waitUntil(20_000L) { isShown("Beta") && isShown("Paper boats drift past the morning") && !isShown("Alpha") }
        compose.onNodeWithText("Beta").performClick()

        compose.runOnIdle { assertEquals(listOf(3 to 2L), played) }
    }

    @Test
    fun `the song from a lyric result is scrolled to and shows its line once`() {
        val tracks = List(80) { song(it + 1L, "Song ${it + 1}") }
        val locator = LyricLocator()
        val target = LyricHit(tracks[60], emptyList(), LyricExcerpt("Paper boats drift past", 6, 11))
        locator.locate(LyricPlace("Playlist", LyricPlace.NETEASE, 11L), target)

        // 打开歌单时本来会滚到上次放的那首
        AppContainer.playHistoryRepo.record(tracks[29])

        show(tracks, locator)

        compose.waitUntil(20_000L) { isShown("Song 61") && isShown("Paper boats drift past") }
        compose.mainClock.advanceTimeBy(2_000L)
        compose.waitForIdle()
        assertTrue(isShown("Song 61"))
        assertFalse(isShown("Song 30"))
        assertFalse(isShown("Song 1"))
    }

    private fun show(tracks: List<SongItem>, locator: LyricLocator = LyricLocator()) {
        val state = NeteaseCollectionDetailUiState(
            loading = false, header = NeteaseCollectionHeader(11L, false, "Playlist", "", 0L, tracks.size), tracks = tracks
        )
        compose.setContent {
            CompositionLocalProvider(LocalLyricLocator provides locator) {
                MaterialTheme {
                    DetailScreen(
                        loaded = state, playlistId = 11L, playlistSource = "netease", onRetry = {},
                        onSongClick = { songs, index -> played += songs.size to songs[index].id }
                    )
                }
            }
        }
    }

    private fun isShown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun string(id: Int) = application.getString(id)

    private fun song(id: Long, name: String, lyric: String? = null) = SongItem(
        id = id, name = name, artist = "Artist", album = "Netease Album", albumId = 0L, durationMs = 200_000L, coverUrl = null,
        matchedLyric = lyric?.let { "[00:01.00]$it" }
    )
}
