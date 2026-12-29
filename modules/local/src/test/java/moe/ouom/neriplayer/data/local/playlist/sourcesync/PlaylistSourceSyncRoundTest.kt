package moe.ouom.neriplayer.data.local.playlist.sourcesync

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.playlistSyncSourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSourceSyncRoundTest {
    @Test
    fun `a refusal ends the requests to that platform for this round`() = runTest {
        val gateway = RecordingGateway()
        gateway.reading = { if (it.remoteId == 60L) REFUSED else full(1L) }
        val round = PlaylistSourceSyncRound(gateway) { Semaphore(1) }

        assertSame(REFUSED, round.read(BILI_60, forceRefresh = true))
        val skipped = round.read(BILI_61, forceRefresh = true) as PlaylistSourceFetchResult.Failed
        assertEquals(PlaylistSyncSourceStatus.INCOMPLETE, skipped.status)
        assertNull("it did nothing wrong itself, so its turn comes first next time", skipped.message)
        assertTrue("another platform is not affected", round.read(NETEASE_50, forceRefresh = true) is PlaylistSourceFetchResult.Updated)
        assertEquals(listOf("read ${BILI_60.sourceKey}", "read ${NETEASE_50.sourceKey}"), gateway.asked)
    }

    @Test
    fun `a refusal in the middle of a reading or during the check counts as well`() = runTest {
        val brokenOff = PlaylistSourceFetchResult.Updated(listOf(song(1L)), "", complete = false, shortfall = REFUSED)
        val reading = RecordingGateway().apply { reading = { brokenOff } }
        PlaylistSourceSyncRound(reading) { Semaphore(1) }.run {
            assertSame(brokenOff, read(BILI_60, forceRefresh = true))
            assertTrue(read(BILI_61, forceRefresh = true) is PlaylistSourceFetchResult.Failed)
        }
        assertEquals(listOf("read ${BILI_60.sourceKey}"), reading.asked)

        val checking = RecordingGateway().apply { checking = { REFUSED } }
        PlaylistSourceSyncRound(checking) { Semaphore(1) }.run {
            val unconfirmed = confirmRemovals(BILI_60, read(BILI_60, forceRefresh = true), listOf("gone")) as PlaylistSourceFetchResult.Updated
            assertFalse(unconfirmed.complete)
            assertTrue(read(BILI_61, forceRefresh = true) is PlaylistSourceFetchResult.Failed)
        }
        assertEquals(listOf("read ${BILI_60.sourceKey}", "check ${BILI_60.sourceKey}"), checking.asked)
    }

    @Test
    fun `playlists that share a source are answered with one reading and one check`() = runTest {
        for (check in listOf(full(1L), full(1L, 2L), REFUSED)) {
            val gateway = RecordingGateway().apply { checking = { check } }
            val round = PlaylistSourceSyncRound(gateway) { Semaphore(1) }
            val answers = List(2) { round.confirmRemovals(BILI_60, round.read(BILI_60, forceRefresh = false), listOf("gone")) }
            assertEquals("the second playlist gets the same answer", answers[0], answers[1])
            assertEquals(listOf("read ${BILI_60.sourceKey}", "check ${BILI_60.sourceKey}"), gateway.asked)
        }
    }

    @Test
    fun `nothing changed is only true for the playlist that asked`() = runTest {
        val gateway = RecordingGateway().apply { reading = { PlaylistSourceFetchResult.Unchanged(it.lastSnapshotSignature.orEmpty()) } }
        val round = PlaylistSourceSyncRound(gateway) { Semaphore(1) }
        round.read(BILI_60, forceRefresh = false)
        round.read(BILI_60, forceRefresh = false)
        assertEquals(2, gateway.asked.size)
    }

    private class RecordingGateway : PlaylistSourceRemoteGateway {
        val asked = ArrayList<String>()
        var reading: (PlaylistSyncSource) -> PlaylistSourceFetchResult = { full(1L) }
        var checking: (PlaylistSyncSource) -> PlaylistSourceFetchResult = { full(1L) }

        override fun hasLogin(type: PlaylistSyncSourceType): Boolean = true

        override suspend fun fetchSource(source: PlaylistSyncSource, forceRefresh: Boolean): PlaylistSourceFetchResult {
            asked += "read ${source.sourceKey}"
            return reading(source)
        }

        override suspend fun listMembers(source: PlaylistSyncSource): PlaylistSourceFetchResult {
            asked += "check ${source.sourceKey}"
            return checking(source)
        }

        override suspend fun loadCandidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate> = emptyList()
    }

    private companion object {
        val REFUSED = PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE, "HTTP 412", refused = true)
        val BILI_60 = source(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 60L)
        val BILI_61 = source(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER, 61L)
        val NETEASE_50 = source(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L)

        fun source(type: PlaylistSyncSourceType, remoteId: Long) =
            PlaylistSyncSource(10L, playlistSyncSourceKey(type, remoteId), type, remoteId, displayName = "Source $remoteId")

        fun full(vararg ids: Long) = PlaylistSourceFetchResult.Updated(ids.map(::song), ids.joinToString(","))

        fun song(id: Long) = SongItem(
            id = id, name = "Song $id", artist = "", album = "", albumId = 0L, durationMs = 0L, coverUrl = null,
            channelId = "bilibili", audioId = id.toString()
        )
    }
}
