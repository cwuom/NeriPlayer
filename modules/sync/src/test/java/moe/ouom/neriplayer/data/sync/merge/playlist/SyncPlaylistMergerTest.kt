package moe.ouom.neriplayer.data.sync.merge.playlist

import java.util.LinkedList
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.merge.engine.TestSyncMergeHost
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncPlaylistMergerTest {
    private val merger = SyncPlaylistMerger(TestSyncMergeHost(), SyncPlaylistBaseline(remoteVersionKnown = true))

    @Test
    fun `a newer song edit survives an older membership change in either direction`() {
        val original = song(1).copy(syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION)
        val base = playlist(50, listOf(original, song(2)))
        val edit = original.copy(customName = "edited", customArtist = "singer", customCoverUrl = "cover")
        val metadata = playlist(500, listOf(edit, song(2)))
        val replacement = playlist(300, listOf(song(3), original.copy(addedAt = 300)))
        verifyBothWays(base, metadata, replacement, listOf(song(3), edit.copy(addedAt = 300)))
    }

    @Test
    fun `a newer explicit reset wins without dropping the other side addition`() {
        val original = song(1).copy(syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION, customName = "edited")
        val reset = original.copy(customName = null)
        val base = playlist(50, listOf(original))
        val metadata = playlist(500, listOf(reset))
        val addition = playlist(300, listOf(original, song(2)))
        verifyBothWays(base, metadata, addition, listOf(reset, song(2)))
    }

    @Test
    fun `a metadata edit cannot restore a cleared legacy member after a checkpoint`() {
        val base = playlist(50, listOf(song(1)))
        val metadata = playlist(500, listOf(song(1).copy(customName = "edited")))
        verifyBothWays(base, metadata, playlist(300, emptyList()), emptyList())
    }

    private fun verifyBothWays(base: SyncPlaylist, a: SyncPlaylist, b: SyncPlaylist, expected: List<SyncSong>) {
        val checkpoint = SyncPlaylistBaseline.capture(listOf(base), SyncResult(true, ""))
        val withBaseline = SyncPlaylistMerger(TestSyncMergeHost(), SyncPlaylistBaseline(true, checkpoint))
        for ((local, remote) in listOf(a to b, b to a)) {
            val merged = withBaseline.mergePlaylist(local, remote, 100L, emptyList()).playlist
            assertEquals(expected.map { it.id }, merged.songs.map { it.id })
            assertEquals(expected.map { it.addedAt }, merged.songs.map { it.addedAt })
            assertEquals(expected.map { it.customName }, merged.songs.map { it.customName })
            assertEquals(expected.map { it.customArtist }, merged.songs.map { it.customArtist })
            assertEquals(expected.map { it.customCoverUrl }, merged.songs.map { it.customCoverUrl })
        }
    }

    @Test
    fun `remote replacement counts unique identities rather than duplicate rows`() {
        val local = playlist(50, listOf(song(1), song(1), song(2)))
        val remote = playlist(200, listOf(song(2), song(3), song(3)))

        val result = merger.mergePlaylist(local, remote, 100, emptyList())

        assertEquals(listOf(2L, 3L), result.playlist.songs.map { it.id })
        assertEquals(1, result.songsAdded)
        assertEquals(1, result.songsRemoved)
    }

    @Test
    fun `concurrent duplicate identities are counted after explicit deletion`() {
        val local = playlist(200, listOf(song(1), song(1), song(2)))
        val remote = playlist(200, listOf(song(2), song(3), song(3)))
        val deletion = SyncPlaylistSongDeletion(playlistId = 7, songId = 1, album = "netease", deletedAt = 300)

        val result = merger.mergePlaylist(local, remote, 100, listOf(deletion))
        val next = merger.mergePlaylist(result.playlist, result.playlist, 100, listOf(deletion))

        assertEquals(listOf(2L, 3L), result.playlist.songs.map { it.id })
        assertEquals(1, result.songsAdded)
        assertEquals(1, result.songsRemoved)
        assertEquals(0, next.songsAdded)
        assertEquals(0, next.songsRemoved)
    }

    private fun playlist(modifiedAt: Long, songs: List<SyncSong>) =
        SyncPlaylist(id = 7, name = "playlist", songs = LinkedList(songs), modifiedAt = modifiedAt, songOrderVersion = 1)

    private fun song(id: Long) = SyncSong(id = id, name = "song $id", album = "netease", addedAt = 10)
}
