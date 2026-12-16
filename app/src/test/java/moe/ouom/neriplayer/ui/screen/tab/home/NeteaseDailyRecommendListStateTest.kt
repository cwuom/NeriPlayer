package moe.ouom.neriplayer.ui.screen.tab.home

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseDailyRecommendPage
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseDailyRecommendPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseDailyRecommendListStateTest {

    @Test
    fun `a loaded history date becomes the shown date together with its reasons`() = runTest {
        val pages = FakePages()
        val state = NeteaseDailyRecommendListState(pages)
        state.load()

        state.selectedDate = "2026-12-15"
        val songs = state.load().getOrThrow()

        assertEquals(listOf(1215L), songs.map { it.id })
        assertEquals("2026-12-15", state.shownDate)
        assertEquals(mapOf(1215L to "2026-12-15"), state.reasons)
    }

    @Test
    fun `a history date that fails to load falls back to the day still on screen`() = runTest {
        val pages = FakePages()
        val state = NeteaseDailyRecommendListState(pages)
        state.load()

        pages.failing = true
        state.selectedDate = "2026-12-15"
        val result = state.load()

        assertTrue(result.isFailure)
        // 列表里还是今天的歌，标题和选中的日期都得跟着留在今天
        assertNull(state.shownDate)
        assertNull(state.selectedDate)
        assertEquals(mapOf(1L to "today"), state.reasons)
    }

    @Test
    fun `a failed refresh of the same day keeps that day selected`() = runTest {
        val pages = FakePages()
        val state = NeteaseDailyRecommendListState(pages)
        state.selectedDate = "2026-12-15"
        state.load()

        pages.failing = true
        assertTrue(state.load().isFailure)

        assertEquals("2026-12-15", state.selectedDate)
        assertEquals("2026-12-15", state.shownDate)
    }

    @Test
    fun `a failure does not undo a date picked while it was loading`() = runTest {
        val pages = FakePages()
        val state = NeteaseDailyRecommendListState(pages)
        state.load()

        pages.failing = true
        pages.beforeFailing = { state.selectedDate = "2026-12-14" }
        state.selectedDate = "2026-12-15"
        state.load()

        assertEquals("2026-12-14", state.selectedDate)
    }

    @Test
    fun `history dates that cannot be fetched just leave the switcher empty`() = runTest {
        val pages = FakePages()
        val state = NeteaseDailyRecommendListState(pages)
        state.loadHistoryDates()
        assertEquals(listOf("2026-12-15", "2026-12-14"), state.historyDates)

        pages.failing = true
        state.loadHistoryDates()
        assertTrue(state.historyDates.isEmpty())
    }

    private class FakePages : NeteaseDailyRecommendPages {
        var failing = false
        var beforeFailing: () -> Unit = {}

        override suspend fun loadToday() = page(1L, "today")

        override suspend fun loadHistoryDates(): List<String> {
            if (failing) throw IOException("offline")
            return listOf("2026-12-15", "2026-12-14")
        }

        override suspend fun loadHistory(date: String) =
            page(date.replace("-", "").takeLast(4).toLong(), date)

        private fun page(id: Long, reason: String): NeteaseDailyRecommendPage {
            if (failing) {
                beforeFailing()
                throw IOException("offline")
            }
            return NeteaseDailyRecommendPage(songs = listOf(song(id)), reasons = mapOf(id to reason))
        }
    }
}

private fun song(id: Long) = SongItem(
    id = id,
    name = "Track $id",
    artist = "Artist",
    album = "Album",
    albumId = 1,
    durationMs = 180_000,
    coverUrl = null
)
