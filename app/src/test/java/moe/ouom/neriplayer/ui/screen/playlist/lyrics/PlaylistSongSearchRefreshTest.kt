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
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchStep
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

    @Before
    fun startContainer() {
        startTestContainer(ApplicationProvider.getApplicationContext<Application>())
    }

    @Test
    fun `a song found by name and by its lyric stays one row while the playlist is refreshed`() {
        val shown = mutableListOf<Shown>()
        compose.setContent {
            val search = rememberPlaylistSongSearch(
                "paper boats", page.songs, searchVisible = true, offlineMode = true, complete = page.complete
            )
            SideEffect { shown += Shown(search.items.map { it.id }, search.lyrics.step) }
        }
        compose.waitUntil(20_000L) { shown.lastOrNull()?.finished == true }

        val before = compose.runOnIdle { shown.size.also { page = Loaded(songs(), complete = true) } }
        compose.waitForIdle()
        // 换了歌单会重新搜歌词，要等新的这次也搜完；中途列重了就不用再等
        compose.waitUntil(20_000L) {
            val after = shown.drop(before)
            after.any { repeats(it.ids) } || (after.any { it.step == LyricSearchStep.READING } && after.last().finished)
        }
        compose.runOnIdle {
            assertEquals(emptyList<Shown>(), shown.filter { repeats(it.ids) })
            assertEquals(listOf(1L, 2L), shown.last().ids)
        }
    }

    private data class Shown(val ids: List<Long>, val step: LyricSearchStep) {
        /** 按歌名的搜索可能比歌词的晚一点出来，两首都在才算搜完 */
        val finished: Boolean get() = step == LyricSearchStep.DONE && ids.size == 2
    }

    private fun repeats(ids: List<Long>) = ids.distinct() != ids

    private fun songs() = listOf(
        song(1L, "Paper boats", "Paper boats drift past"), song(2L, "Morning", "Where paper boats go"), song(3L, "Gamma", "Nothing")
    )

    private fun song(id: Long, name: String, lyric: String) = SongItem(
        id = id, name = name, artist = "Artist", album = "Netease Album", albumId = 0L, durationMs = 200_000L, coverUrl = null,
        matchedLyric = "[00:01.00]$lyric"
    )
}
