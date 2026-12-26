package moe.ouom.neriplayer.data.sync.change

import moe.ouom.neriplayer.data.sync.codec.SyncDataSerializer
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.LEGACY_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncDataChangeDetectorTest {
    @Test
    fun `detects recent play change after previous fifty item window`() {
        val remoteRecent = (1..51).map { recentPlay(it) }
        val mergedRecent = (1..50).map { recentPlay(it) } + recentPlay(9_001)
        val remote = syncData(recentPlays = remoteRecent)
        val merged = syncData(recentPlays = mergedRecent)

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, merged))
    }

    @Test
    fun `detects remembered position change in recent play`() {
        val remote = syncData(recentPlays = listOf(recentPlay(1)))
        val merged = remote.copy(
            recentPlays = listOf(remote.recentPlays.single().copy(resumePositionMs = 75_000L))
        )

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, merged))
    }

    @Test
    fun `sync serialization preserves remembered position`() {
        val data = syncData(
            recentPlays = listOf(recentPlay(1).copy(resumePositionMs = 75_000L))
        )

        listOf(false, true).forEach { useDataSaver ->
            val decoded = SyncDataSerializer.deserialize(
                SyncDataSerializer.serialize(data, useDataSaver)
            )

            assertEquals(75_000L, decoded.recentPlays.single().resumePositionMs)
        }
    }

    @Test
    fun `detects recent play tombstone change after previous hundred item window`() {
        val remoteDeletions = (1..101).map { recentPlayDeletion(it) }
        val mergedDeletions = (1..100).map { recentPlayDeletion(it) } + recentPlayDeletion(9_101)
        val remote = syncData(recentPlayDeletions = remoteDeletions)
        val merged = syncData(recentPlayDeletions = mergedDeletions)

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, merged))
    }

    @Test
    fun `detects playlist song tombstone change after previous five hundred item window`() {
        val remoteDeletions = (1..501).map { playlistSongDeletion(it) }
        val mergedDeletions = (1..500).map { playlistSongDeletion(it) } + playlistSongDeletion(9_501)
        val remote = syncData(playlistSongDeletions = remoteDeletions)
        val merged = syncData(playlistSongDeletions = mergedDeletions)

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, merged))
    }

    @Test
    fun `large identical sections stay stable after full comparison`() {
        val data = syncData(
            recentPlays = (1..51).map { recentPlay(it) },
            recentPlayDeletions = (1..101).map { recentPlayDeletion(it) },
            playlistSongDeletions = (1..501).map { playlistSongDeletion(it) }
        )

        assertFalse(SyncDataChangeDetector.hasDataChanged(data, data.copy()))
    }

    @Test
    fun `detects playlist membership token change`() {
        val remote = syncData(
            playlists = listOf(playlist(song(1).copy(syncMembershipTokens = listOf(token(1L)))))
        )
        val merged = syncData(
            playlists = listOf(playlist(song(1).copy(syncMembershipTokens = listOf(token(2L)))))
        )

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, merged))
    }

    @Test
    fun `a later playlist deletion is uploaded while newer edit times alone are not`() {
        val active = playlist(song(1))
        val deleted = active.copy(songs = emptyList(), isDeleted = true)
        fun changed(remote: SyncPlaylist, merged: SyncPlaylist) =
            SyncDataChangeDetector.hasDataChanged(SyncData(playlists = listOf(remote)), SyncData(playlists = listOf(merged)))

        assertTrue(changed(deleted, deleted.copy(modifiedAt = 2L)))
        assertFalse(changed(deleted, deleted.copy()))
        assertFalse(changed(active, active.copy(modifiedAt = 2L)))
    }

    @Test
    fun `only the order of playlists that still exist is compared`() {
        val active = listOf(1L, 2L).map { playlist(song(1)).copy(id = it) }
        val deleted = listOf(3L, 4L).map { playlist(song(1)).copy(id = it, isDeleted = true) }
        fun changed(merged: List<SyncPlaylist>) =
            SyncDataChangeDetector.hasDataChanged(SyncData(playlists = active + deleted), SyncData(playlists = merged))

        assertFalse(changed(active + deleted.reversed()))
        assertTrue(changed(active.reversed() + deleted))
        assertTrue(changed(active + deleted.take(1)))
        assertTrue(changed(active + deleted.first() + deleted.last().copy(id = 5L)))
    }

    @Test
    fun `detects sync metadata version upgrade`() {
        val remote = syncData(
            playlists = listOf(
                playlist(song(1).copy(syncMetadataVersion = LEGACY_SYNC_METADATA_VERSION))
            )
        )
        val merged = syncData(
            playlists = listOf(
                playlist(song(1).copy(syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION))
            )
        )

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, merged))
    }

    @Test
    fun `B1 detects dislike entry and deletion changes`() {
        val remote = syncData(
            dislikeEntries = listOf(dislikeEntry(1, suppressUsed = 0)),
            dislikeDeletions = listOf(dislikeDeletion(2, deletedAt = 100L)),
        )
        val mergedEntries = remote.copy(
            dislikeEntries = listOf(remote.dislikeEntries.single().copy(suppressUsed = 1)),
        )
        val mergedDeletions = remote.copy(
            dislikeDeletions = listOf(remote.dislikeDeletions.single().copy(deletedAt = 200L)),
        )

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, mergedEntries))
        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, mergedDeletions))
        assertFalse(SyncDataChangeDetector.hasDataChanged(remote, remote.copy()))
    }

    @Test
    fun `detects dislike title and subtitle changes without a new policy revision`() {
        val entry = dislikeEntry(1, suppressUsed = 2)
        val remote = syncData(dislikeEntries = listOf(entry))

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, remote.copy(
            dislikeEntries = listOf(entry.copy(title = "Artist")),
        )))
        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, remote.copy(
            dislikeEntries = listOf(entry.copy(subtitle = "Label")),
        )))
    }

    @Test
    fun `detects observed token change in playlist deletion`() {
        val remote = syncData(
            playlistSongDeletions = listOf(
                playlistSongDeletion(1).copy(removedMembershipTokens = listOf(token(1L)))
            )
        )
        val merged = syncData(
            playlistSongDeletions = listOf(
                playlistSongDeletion(1).copy(removedMembershipTokens = listOf(token(2L)))
            )
        )

        assertTrue(SyncDataChangeDetector.hasDataChanged(remote, merged))
    }

    private fun syncData(
        playlists: List<SyncPlaylist> = emptyList(),
        recentPlays: List<SyncRecentPlay> = emptyList(),
        recentPlayDeletions: List<SyncRecentPlayDeletion> = emptyList(),
        playlistSongDeletions: List<SyncPlaylistSongDeletion> = emptyList(),
        dislikeEntries: List<SyncDislikeEntry> = emptyList(),
        dislikeDeletions: List<SyncDislikeDeletion> = emptyList(),
    ): SyncData {
        return SyncData(
            deviceId = "device",
            deviceName = "test-device",
            playlists = playlists,
            recentPlays = recentPlays,
            recentPlayDeletions = recentPlayDeletions,
            playlistSongDeletions = playlistSongDeletions,
            dislikeEntries = dislikeEntries,
            dislikeDeletions = dislikeDeletions,
        )
    }

    private fun dislikeEntry(index: Int, suppressUsed: Int): SyncDislikeEntry = SyncDislikeEntry(
        key = "netease:$index",
        kind = "SONG",
        suppressCount = 3,
        suppressUsed = suppressUsed,
        updatedAtMs = 10L,
    )

    private fun dislikeDeletion(index: Int, deletedAt: Long): SyncDislikeDeletion =
        SyncDislikeDeletion(key = "netease:$index", kind = "SONG", deletedAt = deletedAt)

    private fun recentPlay(index: Int): SyncRecentPlay {
        val song = song(index)
        return SyncRecentPlay(
            songId = song.id,
            song = song,
            playedAt = 10_000L - index,
            deviceId = "device"
        )
    }

    private fun recentPlayDeletion(index: Int): SyncRecentPlayDeletion {
        return SyncRecentPlayDeletion(
            songId = index.toLong(),
            album = "album-$index",
            mediaUri = "https://media.example/$index",
            deletedAt = 20_000L - index,
            deviceId = "device"
        )
    }

    private fun playlistSongDeletion(index: Int): SyncPlaylistSongDeletion {
        return SyncPlaylistSongDeletion(
            playlistId = 7L,
            songId = index.toLong(),
            album = "album-$index",
            mediaUri = "https://media.example/$index",
            deletedAt = 30_000L - index,
            deviceId = "device"
        )
    }

    private fun song(index: Int): SyncSong {
        return SyncSong(
            id = index.toLong(),
            name = "song-$index",
            artist = "artist",
            album = "album-$index",
            mediaUri = "https://media.example/$index",
            addedAt = index.toLong()
        )
    }

    private fun playlist(song: SyncSong): SyncPlaylist {
        return SyncPlaylist(
            id = 7L,
            name = "playlist",
            songs = listOf(song),
            createdAt = 1L,
            modifiedAt = 1L
        )
    }

    private fun token(counter: Long): SyncCausalToken {
        return SyncCausalToken("device", counter)
    }
}
