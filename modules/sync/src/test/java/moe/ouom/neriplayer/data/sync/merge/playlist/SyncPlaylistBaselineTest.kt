package moe.ouom.neriplayer.data.sync.merge.playlist

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.data.model.sync.ConflictResolution
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.merge.engine.TestSyncMergeHost
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongDetails
import moe.ouom.neriplayer.data.sync.playlist.normalizedForDisplayOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlaylistBaselineTest {
    @Test
    fun `a checkpoint of the previous version is still read and written unchanged`() {
        val old = playlist("old", song(1))
        val baseline = SyncPlaylistBaseline(true, OLD_CHECKPOINT)
        assertEquals(false to true, baseline.nameChanges(old, playlist("new")))
        assertEquals(true to false, baseline.membershipChanges(playlist("old", song(2)), old))
        assertFalse(baseline.namesAlternate(old, old))
        assertNull(baseline.alternatingMembers(old, old))
        // 歌单没有变过就不多存内容，写出来的和旧版一样
        assertEquals(OLD_CHECKPOINT, captured(old))
        assertEquals(OLD_CHECKPOINT, captured(old, OLD_CHECKPOINT))
    }

    @Serializable
    private data class PreviousSnapshot(
        val local: String,
        val remote: String? = null,
        val members: String? = null,
        val details: Map<String, List<String>>? = null,
        val publishing: Map<String, List<String>>? = null
    )

    @Test
    fun `the previous reader keeps the current checkpoint and song publications stay separate`() {
        val first = playlist("a", song(1))
        val second = playlist("b", song(2))
        val checkpoint = checkpointAfter(first, second, first)
        val legacy = Json.decodeFromString<Map<Long, PreviousSnapshot>>(checkpoint).getValue(first.id)
        val original = Json.decodeFromString<Map<Long, PreviousSnapshot>>(captured(first)).getValue(first.id)
        assertEquals(original, legacy.copy(publishing = null))

        val baseline = SyncPlaylistBaseline(true, checkpoint)
        assertNull(baseline.songDetailsSent(first.id))
        val sent = mapOf("abc" to listOf("title"))
        val pending = baseline.beforePublication(listOf(first), listOf(first)) { _, _, _, _ -> sent }
        val publishing = SyncPlaylistBaseline(true, pending)
        assertEquals(sent, publishing.songDetailsSent(first.id))
        assertTrue(publishing.namesAlternate(second, first))
        val confirmed = publishing.afterPublication(listOf(first), listOf(first), SyncResult(true, ""), SyncSongDetails::confirm)
        val saved = SyncPlaylistBaseline(true, confirmed)
        assertNull(saved.songDetailsSent(first.id))
        assertNotNull(saved.alternatingMembers(second, first))
    }

    @Test
    fun `versions that came round again are recognised until somebody edits`() {
        val first = playlist("a", song(1))
        val second = playlist("b", song(2))
        val once = SyncPlaylistBaseline(true, checkpointAfter(first, second))
        assertFalse(once.namesAlternate(first, second))
        assertNull(once.alternatingMembers(first, second))

        val again = SyncPlaylistBaseline(true, checkpointAfter(first, second, first))
        assertTrue(again.namesAlternate(second, first))
        assertNotNull(again.alternatingMembers(second, first))
        val edited = second.copy(modifiedAt = second.modifiedAt + 1)
        assertFalse(again.namesAlternate(edited, first))
        assertNull(again.alternatingMembers(edited, first))
        val reordered = first.copy(modifiedAt = edited.modifiedAt)
        assertFalse(again.namesAlternate(edited, reordered))
        assertNull(again.alternatingMembers(edited, reordered))
        val unseen = playlist("c", song(3))
        assertFalse(again.namesAlternate(unseen, first))
        assertNull(again.alternatingMembers(unseen, first))
        assertFalse(again.namesAlternate(second.copy(id = 8), first.copy(id = 8)))
        assertNull(SyncPlaylistBaseline().alternatingMembers(second, first))
    }

    @Test
    fun `only the last four versions are kept`() {
        val versions = List(6) { playlist("name $it", song(it.toLong())) }
        // 现在是 4，记着的是 2、3、4、5
        val checkpoint = checkpointAfter(*versions.toTypedArray(), versions[4])
        val baseline = SyncPlaylistBaseline(true, checkpoint)
        assertTrue(baseline.namesAlternate(versions[2], versions[4]))
        assertNotNull(baseline.alternatingMembers(versions[2], versions[4]))
        assertFalse(baseline.namesAlternate(versions[1], versions[4]))
        assertNull(baseline.alternatingMembers(versions[1], versions[4]))
    }

    @Test
    fun `a published name counts as a version of its own`() {
        val first = playlist("a")
        val second = playlist("b")
        val published = SyncPlaylistBaseline(checkpoint = checkpointAfter(first)).afterPublication(
            listOf(second), listOf(second), SyncResult(true, ""), SyncSongDetails::confirm
        )
        val baseline = SyncPlaylistBaseline(true, captured(first, published))
        assertTrue(baseline.namesAlternate(second, first))
    }

    @Test
    fun `both sides pick the same name once the names alternate`() {
        for ((lower, higher) in listOf("a" to "b", "\uFF08old\uFF09" to "\uD83C\uDFB5 songs", "list" to "list 2")) {
            assertEquals(higher, nameAfterMerging(local = lower, remote = higher))
            assertEquals(higher, nameAfterMerging(local = higher, remote = lower))
        }
    }

    @Test
    fun `a checkpoint does not depend on where a merge left the songs`() {
        val merged = playlist("list", song(1, addedAt = 199), song(2, addedAt = 200))
        val applied = merged.normalizedForDisplayOrder()
        assertEquals(listOf(2L, 1L), applied.songs.map { it.id })
        assertEquals(captured(applied), captured(merged))
        assertEquals(false to false, SyncPlaylistBaseline(true, captured(merged)).membershipChanges(applied, applied))
    }

    /** 加入时间相同的歌只能按列表里的先后排，两端各以自己的为准就仍然会来回换 */
    @Test
    fun `both sides merge alternating songs into the same list`() {
        val here = playlist("list", song(1), song(2), song(3))
        val there = playlist("list", song(3), song(1), song(2))
        val orders = listOf(here to there, there to here).map { (local, remote) ->
            mergerAfter(remote, local, remote).mergePlaylist(local, remote, 100L, emptyList()).playlist.songs.map { it.id }
        }
        assertEquals(listOf(1L, 2L, 3L), orders.first().sorted())
        assertEquals(orders.first(), orders.last())
    }

    /** [remote] 是目标现在的样子，[local] 刚从另一个目标收到，两个名称都已经轮到过 */
    private fun nameAfterMerging(local: String, remote: String): String {
        val here = playlist(local)
        val there = playlist(remote)
        val merged = mergerAfter(there, here, there).mergePlaylist(here, there, 100L, emptyList())
        assertFalse(merged.conflict?.resolution == ConflictResolution.MANUAL_REQUIRED)
        return merged.playlist.name
    }

    private fun mergerAfter(vararg versions: SyncPlaylist) =
        SyncPlaylistMerger(TestSyncMergeHost(), SyncPlaylistBaseline(true, checkpointAfter(*versions)))

    private fun checkpointAfter(vararg versions: SyncPlaylist): String =
        checkNotNull(versions.fold<_, String?>(null) { checkpoint, version -> captured(version, checkpoint) })

    private fun captured(playlist: SyncPlaylist, previous: String? = null) =
        SyncPlaylistBaseline(checkpoint = previous).captureNext(listOf(playlist), SyncResult(true, ""))

    private fun playlist(name: String, vararg songs: SyncSong) =
        SyncPlaylist(id = 7, name = name, songs = songs.toList(), modifiedAt = 50, songOrderVersion = 1)

    private fun song(id: Long, addedAt: Long = 10) = SyncSong(id = id, name = "song $id", album = "netease", addedAt = addedAt)

    private companion object {
        /** 2026-12-27 以前的版本写下的内容：名称是 old，歌单里只有 1 号歌 */
        const val OLD_CHECKPOINT = """{"7":{"local":"cba06b5736faf67e54b07b561eae94395e774c517a7d910a54369e1263ccfbd4",""" +
            """"members":"97574f576aeefced34d810b0fcfe04231163df7170810bae71351361678d76a5"}}"""
    }
}
