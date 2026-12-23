package moe.ouom.neriplayer.ui.screen.mod.list

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteasePlaylistSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeNeteaseSongSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModHomeOrderTest {
    private val playlists = List(3) { PlaylistSummary(it.toLong(), "list $it", "", 0L, 1) }
    private val songs = List(2) { SongItem(it.toLong(), "song $it", "artist", "album", 1L, 200_000L, null) }
    private val sections = mutableListOf<String>()
    private var answer: (List<*>) -> List<*> = { it.reversed() }
    private val order = ModHomeOrder { group ->
        sections += "${group.source}/${group.section}"
        answer(group.items)
    }
    private val home = HomeUiState(
        radarPlaylists = HomeSectionState(items = playlists),
        trendingSongSections = listOf(HomeNeteaseSongSectionState(NeteaseHomeSongSource.TOP_HOT, HomeSectionState(items = songs))),
        playlistSections = listOf(HomeNeteasePlaylistSectionState(NeteaseHomePlaylistSource.HOT_PLAYLISTS, HomeSectionState()))
    )

    @Test
    fun theFirstLookIsUnchangedAndEveryGroupIsAskedOnce() = runTest {
        assertEquals(home, order.arrange(home))
        var answers = 0
        order.ask(home) { answers++ }

        assertEquals(sections.size, answers)
        assertEquals(listOf("netease/top_hot", "netease/radar_playlists"), sections)
        assertEquals(songs.reversed(), order.arrange(home).trendingSongSections.single().section.items)
        assertEquals(playlists.reversed(), order.arrange(home).radarPlaylists.items)
        val asked = sections.size
        order.ask(home.copy(radarPlaylists = home.radarPlaylists.copy(loading = true))) { answers++ }
        assertEquals("the same lists are not asked about again", asked, sections.size)
    }

    @Test
    fun aGroupThatWasEmptiedDisappearsWithItsTitle() = runTest {
        answer = { emptyList<Any>() }
        order.ask(home) {}
        val shown = order.arrange(home)

        assertTrue(shown.radarPlaylists.hidden)
        assertFalse("nothing loaded yet is not the same as emptied", shown.playlistSections.single().section.hidden)
    }

    @Test
    fun oldListsAreForgotten() = runTest {
        order.ask(home) {}
        val fresh = home.copy(radarPlaylists = HomeSectionState(items = playlists.toList()))
        order.ask(fresh) {}

        assertEquals(playlists, order.arrange(home).radarPlaylists.items)
        assertEquals(playlists.reversed(), order.arrange(fresh).radarPlaylists.items)
    }
}
