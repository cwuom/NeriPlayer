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
        assertEquals(listOf(2L, 1L), LocalPlaylistHistoryStore(temp.root).readIndex()?.map { it.id })
        File(temp.root, "entries").mkdirs()
        File(temp.root, "entries/1.json.gz").writeText("x")
        File(temp.root, "entries/9.json.gz").writeText("x")
        File(temp.root, "entries/1.json.gz.tmp").writeText("x")
        store.deleteOrphans(setOf(1L, 2L))
        assertEquals(listOf("1.json.gz"), File(temp.root, "entries").list()!!.sorted())

        File(temp.root, "index.json").writeText("{broken")
        // 读不出来和不存在要区分开，否则会把完整的记录文件当成孤儿删掉
        assertNull(store.readIndex())
    }

    @Test
    fun `index with an incomplete summary is treated as unreadable`() {
        val store = LocalPlaylistHistoryStore(temp.root)
        store.writeIndex(listOf(summary(2), summary(1)))
        // 合法 JSON，但其中一条缺了 action
        File(temp.root, "index.json").writeText(
            File(temp.root, "index.json").readText().replaceFirst("\"action\":\"ADD_SONGS\",", "")
        )
        assertNull(store.readIndex())
    }

    @Test
    fun `clear fails loudly when files cannot be deleted`() {
        val store = LocalPlaylistHistoryStore(temp.root)
        store.writeEntry(LocalPlaylistHistoryEntry(1L, 1L, LocalPlaylistHistoryAction.RENAME, emptyList()))
        val entries = File(temp.root, "entries")
        entries.setWritable(false)
        try {
            assertTrue(runCatching { store.clear() }.isFailure)
        } finally {
            entries.setWritable(true)
        }
        store.clear()
        assertTrue(!entries.exists())
    }

    @Test
    fun `corrupted index is rebuilt from entry files including undo links`() {
        val store = LocalPlaylistHistoryStore(temp.root)
        val change = LocalPlaylistHistoryChange(playlistId = 1L, nameBefore = "P", nameAfter = "Q")
        store.writeEntry(LocalPlaylistHistoryEntry(1L, 1L, LocalPlaylistHistoryAction.RENAME, listOf(change)))
        store.writeEntry(LocalPlaylistHistoryEntry(2L, 2L, LocalPlaylistHistoryAction.UNDO, listOf(change), revertOf = listOf(1L)))
        File(temp.root, "index.json").writeText("{broken")

        val rebuilt = store.rebuildIndexFromEntries()

        assertEquals(listOf(2L, 1L), rebuilt.map { it.id })
        assertEquals(2L, rebuilt.last().revertedBy)
    }

    @Test
    fun `recorder keeps history when the index is unreadable`() = kotlinx.coroutines.runBlocking {
        val store = LocalPlaylistHistoryStore(temp.root)
        val change = LocalPlaylistHistoryChange(playlistId = 1L, nameBefore = "P", nameAfter = "Q")
        val now = System.currentTimeMillis()
        store.writeEntry(LocalPlaylistHistoryEntry(now, now, LocalPlaylistHistoryAction.RENAME, listOf(change)))
        File(temp.root, "index.json").writeText("{broken")

        val recorder = LocalPlaylistHistoryRecorder(store)
        recorder.awaitIdle()

        assertEquals(listOf(now), recorder.summaries.value.map { it.id })
        assertEquals(listOf(now), LocalPlaylistHistoryStore(temp.root).readIndex()?.map { it.id })
    }

    @Test
    fun `clear reports a failed index write to the caller`() = kotlinx.coroutines.runBlocking {
        val store = LocalPlaylistHistoryStore(temp.root)
        val change = LocalPlaylistHistoryChange(playlistId = 1L, nameBefore = "P", nameAfter = "Q")
        val now = System.currentTimeMillis()
        store.writeEntry(LocalPlaylistHistoryEntry(now, now, LocalPlaylistHistoryAction.RENAME, listOf(change)))
        store.writeIndex(listOf(LocalPlaylistHistoryEntry(now, now, LocalPlaylistHistoryAction.RENAME, listOf(change)).toSummary(10)))
        val recorder = LocalPlaylistHistoryRecorder(store)
        recorder.awaitIdle()
        // 索引所在目录不可写，模拟磁盘写入失败
        temp.root.setWritable(false)
        try {
            val failure = runCatching { recorder.clear(1L) }.exceptionOrNull()
            assertTrue("clear should fail, got $failure", failure != null)
            assertEquals(listOf(now), recorder.summaries.value.map { it.id })
        } finally {
            temp.root.setWritable(true)
        }
    }

    @Test
    fun `recorded positions are restored in ascending order and clamped`() {
        val current = listOf("b", "a", "c", "d")
        assertEquals(listOf("a", "b", "c", "d"), placeAtRecordedIndices(current, listOf("a" to 0, "b" to 1)))
        assertEquals(listOf("c", "d", "a"), placeAtRecordedIndices(listOf("a", "c", "d"), listOf("a" to 9)))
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
