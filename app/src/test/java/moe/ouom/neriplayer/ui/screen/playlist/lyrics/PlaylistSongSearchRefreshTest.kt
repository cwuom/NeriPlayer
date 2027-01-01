package moe.ouom.neriplayer.ui.screen.playlist.lyrics

import android.app.Application
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 先显示存下来的歌单，联网读完后内容一样但都是新对象 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class)
class PlaylistSongSearchRefreshTest {
    @get:Rule val compose = createComposeRule()

    private class Loaded(val songs: List<SongItem>, val complete: Boolean)

    private var page by mutableStateOf(Loaded(songs(), complete = false))
    private var shown: PlaylistSongSearch<SongItem>? = null

    @Before
    fun startContainer() {
        startTestContainer(ApplicationProvider.getApplicationContext<Application>())
    }

    @Test
    fun `a song found by name and by its lyric stays one row while the playlist is refreshed`() {
        val rows = mutableListOf<List<Long>>()
        compose.setContent {
            val search = rememberPlaylistSongSearch(
                "paper boats", page.songs, searchVisible = true, offlineMode = true, complete = page.complete
            )
            shown = search
            SideEffect { rows += search.items.map { it.id } }
        }
        waitForBoth()

        compose.runOnIdle { page = Loaded(songs(), complete = true) }
        waitForBoth()
        compose.runOnIdle { assertEquals(emptyList<List<Long>>(), rows.filter { it.distinct() != it }) }
    }

    /** 歌词的结果比歌名的晚到。要等到列出来的都是这一次读到的歌，刷新前的结果不算 */
    private fun waitForBoth() = compose.waitUntil(20_000L) {
        val items = shown?.items.orEmpty()
        items.mapTo(HashSet()) { it.id } == setOf(1L, 2L) && page.songs.any { it === items.last() }
    }

    private fun songs() = listOf(
        song(1L, "Paper boats", "Paper boats drift past"), song(2L, "Morning", "Where paper boats go"), song(3L, "Gamma", "Nothing")
    )

    private fun song(id: Long, name: String, lyric: String) = SongItem(
        id = id, name = name, artist = "Artist", album = "Netease Album", albumId = 0L, durationMs = 200_000L, coverUrl = null,
        matchedLyric = "[00:01.00]$lyric"
    )
}
