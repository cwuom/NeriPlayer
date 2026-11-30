package moe.ouom.neriplayer.data.playlist.history

import java.io.File
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalPlaylistHistoryStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun summary(id: Long, time: Long = id, size: Long = 10L) = LocalPlaylistHistorySummary(
        id = id, time = time, action = LocalPlaylistHistoryAction.ADD_SONGS,
        playlistIds = listOf(1L), playlistNames = listOf("P"), sizeBytes = size
    )

    @Test
    fun `entries round trip compressed and corrupted files read as missing`() {
        val store = LocalPlaylistHistoryStore(temp.root)
        val song = SongItem(1, "Song", "Artist", "Album", 0, 1000, null)
        val entry = LocalPlaylistHistoryEntry(
            id = 5L, time = 5L, action = LocalPlaylistHistoryAction.REMOVE_SONGS,
            changes = listOf(
                LocalPlaylistHistoryChange(
                    playlistId = 1L, nameBefore = "P", nameAfter = "P",
                    removed = List(200) { LocalPlaylistHistoryRemovedSong(song.copy(id = it.toLong()), "k$it", it) }
                )
            )
        )
        val size = store.writeEntry(entry)
        assertEquals(entry, store.readEntry(5L))
        // 200 首完整歌曲压缩后应远小于未压缩的 JSON
        assertTrue("compressed size $size", size < 8_000)

        File(temp.root, "entries/5.json.gz").writeText("garbage")
        assertNull(store.readEntry(5L))
    }

    @Test
    fun `index survives reload and orphans and temp files are cleaned`() {
        val store = LocalPlaylistHistoryStore(temp.root)
        store.writeIndex(listOf(summary(2), summary(1)))
        assertEquals(listOf(2L, 1L), LocalPlaylistHistoryStore(temp.root).readIndex().map { it.id })
        File(temp.root, "entries").mkdirs()
        File(temp.root, "entries/1.json.gz").writeText("x")
        File(temp.root, "entries/9.json.gz").writeText("x")
        File(temp.root, "entries/1.json.gz.tmp").writeText("x")
        store.deleteOrphans(setOf(1L, 2L))
        assertEquals(listOf("1.json.gz"), File(temp.root, "entries").list()!!.sorted())

        File(temp.root, "index.json").writeText("{broken")
        assertEquals(emptyList<LocalPlaylistHistorySummary>(), store.readIndex())
    }

    @Test
    fun `pruning keeps newest entries within count size and age limits`() {
        val summaries = (1L..10L).map { summary(it, time = it * 1_000, size = 100) }
        val limits = LocalPlaylistHistoryLimits(maxEntries = 6, maxTotalBytes = 450, maxAgeMs = 7_500)
        assertEquals(listOf(10L, 9L, 8L, 7L), pruneLocalPlaylistHistory(summaries, limits, now = 10_000).map { it.id })
        // 单条超过总预算时至少保留最新一条，刚做的操作总能撤销
        val huge = listOf(summary(11, time = 11_000, size = 10_000))
        assertEquals(listOf(11L), pruneLocalPlaylistHistory(huge, limits, now = 11_000).map { it.id })
    }
}
