package moe.ouom.neriplayer.ui.viewmodel.mod

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliSearchVideoMeta
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchFetchResult
import moe.ouom.neriplayer.ui.viewmodel.tab.ExploreSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock

class ModSearchAdjustmentTest {
    private val found = ExploreSearchFetchResult(
        items = (1L..3L).map { ExploreSearchResult.Song(song(it), BiliSearchVideoMeta(titleHtml = "<em>$it</em>", playCount = it)) },
        page = 1,
        hasMore = false
    )

    @Test
    fun `videos keep their details after a mod picks sorts and renames them`() = runTest {
        val renamed = song(3L).copy(name = "Renamed")

        val adjusted = found.adjustedByMods("bilibili", "query", lists { listOf(renamed, it.first()) })

        assertEquals(listOf(renamed, song(1L)), adjusted.songs)
        assertEquals(listOf(3L, 1L), adjusted.items.map { (it as ExploreSearchResult.Song).biliMeta?.playCount })
    }

    @Test
    fun `results no mod touched are passed on as they are`() = runTest {
        assertSame(found, found.adjustedByMods("bilibili", "query", lists { it }))
    }

    @Suppress("UNCHECKED_CAST")
    private fun lists(arrange: (List<SongItem>) -> List<SongItem>): ModLists =
        mock(ModLists::class.java) { call -> arrange(call.arguments[2] as List<SongItem>) }

    private fun song(id: Long) = SongItem(id = id, name = "Song $id", artist = "", album = "", albumId = 0L, durationMs = 0L, coverUrl = null)
}
