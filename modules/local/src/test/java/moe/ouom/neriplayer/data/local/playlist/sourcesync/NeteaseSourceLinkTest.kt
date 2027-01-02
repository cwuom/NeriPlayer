package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NeteaseSourceLinkTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val local = LocalPlaylistRepository.createForTest(context, File(context.cacheDir, "${UUID.randomUUID()}.json"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val records = NeteaseLinkRecords.get(context)
    private val source = PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "Mine")
    private val other = PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, 51L, displayName = "Other")
    private val remote = mutableListOf(1L)
    private val otherSongs = mutableListOf(1L, 2L)
    private var delayVisibility = false
    private var failRead = false
    private var complete = true
    private var writable = true
    private var loseResponse = false
    @Volatile private var offline = false
    private val offlineAttempt = CompletableDeferred<Unit>()
    private var beforeRead: suspend (PlaylistSyncSource) -> Unit = {}
    private var onWrite: suspend () -> Unit = {}
    private val sent = mutableListOf<Long>()
    private val gateway = object : PlaylistSourceRemoteGateway {
        override fun hasLogin(type: PlaylistSyncSourceType) = true
        override suspend fun loadCandidates(type: PlaylistSyncSourceType) = listOf(source)
        override suspend fun fetchSource(source: PlaylistSyncSource, forceRefresh: Boolean): PlaylistSourceFetchResult {
            beforeRead(source)
            if (failRead) return PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.FAILED)
            val songs = if (source.remoteId == other.remoteId) otherSongs else remote.filterNot { delayVisibility && it == 3L }
            return PlaylistSourceFetchResult.Updated(songs.map(::song), songs.joinToString(), complete = complete)
        }
        override suspend fun listMembers(source: PlaylistSyncSource) = fetchSource(source, true)
    }
    private val manager = PlaylistSourceSyncManager(
        scope, PlaylistSourceSyncRepository(InMemorySourceSyncDao()),
        LocalPlaylistRepositorySourceTargetStore { local }, gateway,
        object : PlaylistSourceSyncScheduler {
            override fun updatePeriodicSchedule(enabled: Boolean) = Unit
        },
        isOffline = { offline.also { if (it) offlineAttempt.complete(Unit) } },
        neteaseLink = NeteaseSourceLink(records, { if (writable) 42L else null }) { playlist, owner, ids, wanted ->
            check(playlist == 50L && owner == 42L && wanted())
            if (writable) {
                onWrite()
                sent += ids
                remote += ids
                if (loseResponse) emptySet() else ids.toSet()
            } else emptySet()
        }
    )

    @After
    fun close() {
        scope.cancel()
        local.playlists.value.forEach { records.set(it.id, null) }
    }

    private fun song(id: Long) = SongItem(
        id, "Song $id", "Artist", "${SongSourceTags.NETEASE}Album", 0L, 1000L, null,
        channelId = "netease", audioId = id.toString()
    )

    private suspend fun bind(): Long {
        val playlist = local.createPlaylistWithSongs("Local", listOf(song(1), song(2)))
        manager.saveConfigAndSync(playlist.id, true, listOf(source))
        return playlist.id
    }

    private fun ids() = local.playlists.value.single().songs.map { it.id }.toSet()

    // 上一轮会先发布结果再释放锁，不能把跳过的同步当作已验证
    private suspend fun syncSettled(id: Long): PlaylistSourceSyncResult = withTimeout(10_000L) {
        var result = manager.syncPlaylist(id)
        while (result.skippedBecauseBusy) {
            delay(10L)
            result = manager.syncPlaylist(id)
        }
        result
    }

    @Test
    fun sharedSongsFollowConfirmedRemovalsAndLocalOnlySongsStay() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        remote.clear()
        complete = false
        assertTrue(syncSettled(id).hasFailures)
        assertEquals(setOf(1L, 2L), ids())
        complete = true
        assertEquals(1, syncSettled(id).removedCount)
        assertEquals(setOf(2L), ids())
        assertTrue(sent.isEmpty())
    }

    private suspend fun bindTwoSources(): Long {
        val id = bind()
        manager.saveConfigAndSync(id, true, listOf(source, other))
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        remote.clear()
        assertEquals(0, syncSettled(id).removedCount)
        assertEquals(setOf(1L, 2L), ids())
        return id
    }

    @Test
    fun sharedMemberFollowsTheLastSourceButUnlinkedLocalMemberStays() = runBlocking {
        val id = bindTwoSources()
        otherSongs.clear()
        complete = false
        assertEquals(0, syncSettled(id).removedCount)
        complete = true
        assertEquals(1, syncSettled(id).removedCount)
        assertEquals(setOf(2L), ids())
    }

    @Test
    fun readdedMemberDoesNotInheritThePreviousSharedRemoval() = runBlocking {
        val id = bindTwoSources()
        offline = true
        local.removeSongFromPlaylist(id, song(1))
        local.addSongToPlaylist(id, song(1))
        withTimeout(10_000L) { offlineAttempt.await() }
        otherSongs.clear()
        writable = false
        offline = false
        assertTrue(syncSettled(id).hasFailures)
        assertEquals(setOf(1L, 2L), ids())
    }

    @Test
    fun unlinkingTheLastSourceWithKeepDoesNotRemoveSharedSongs() = runBlocking {
        val id = bindTwoSources()
        manager.removeSource(id, other.sourceKey, removeExclusiveSongs = false)
        syncSettled(id)
        assertEquals(setOf(1L, 2L), ids())
    }

    @Test
    fun aDownloadedCopyIsSentAsTheSongItCameFrom() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        val path = File(context.cacheDir, "3.mp3").absolutePath
        CoverUrlMapper.installForTest(CoverUrlMapper.createForTest())
        try {
            local.addSongsToPlaylist(id, listOf(song(3).copy(mediaUri = path, localFilePath = path, sourceStableKey = song(3).stableKey())))
            syncSettled(id)
        } finally {
            CoverUrlMapper.installForTest(null)
        }
        assertEquals(listOf(3L), sent)
        assertTrue(records.pending(id).isEmpty())
    }

    @Test
    fun addingLocallyTriggersUploadWithoutReopeningAndCloudRemovalDoesNotLoop() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        val unknown = song(6).copy(channelId = null, audioId = null, album = "Album")
        val bili = song(5).copy(channelId = "bilibili", album = "Bilibili")
        local.addSongsToPlaylist(id, listOf(song(2), song(3), song(4), bili, unknown))
        withTimeout(10_000L) {
            manager.runtimeStates.first { it[id]?.lastResult?.sourceOutcomes?.singleOrNull()?.trackCount == 3 }
        }
        assertEquals(setOf(3L, 4L), sent.toSet())
        remote.remove(3L)
        assertEquals(1, syncSettled(id).removedCount)
        assertEquals(setOf(1L, 2L, 4L, 5L, 6L), ids())
        assertEquals(2, sent.size)
        assertTrue(records.pending(id).isEmpty())
    }

    @Test
    fun offlineAdditionSurvivesFailureButUndoneAdditionIsNeverSent() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        offline = true
        local.addSongsToPlaylist(id, listOf(song(3), song(4)))
        withTimeout(10_000L) { offlineAttempt.await() }
        local.removeSongFromPlaylist(id, song(4))
        remote.clear()
        remote += 7L
        writable = false
        offline = false
        assertTrue(syncSettled(id).hasFailures)
        assertEquals(setOf(2L, 3L, 7L), ids())
        assertTrue(records.pending(id).isNotEmpty())
        writable = true
        assertFalse(syncSettled(id).hasFailures)
        assertEquals(listOf(3L), sent)
        assertTrue(records.pending(id).isEmpty())
    }

    @Test
    fun removingASongDuringUploadDoesNotImportItBack() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        onWrite = { local.removeSongFromPlaylist(id, song(3)) }
        local.addSongToPlaylist(id, song(3))
        withTimeout(10_000L) {
            manager.runtimeStates.first { it[id]?.lastResult?.sourceOutcomes?.singleOrNull()?.trackCount == 2 }
        }
        assertEquals(listOf(3L), sent)
        assertEquals(setOf(1L, 2L), ids())
        syncSettled(id)
        assertEquals(setOf(1L, 2L), ids())
    }

    @Test
    fun lostResponseDoesNotReimportAnUndoneAdditionEvenOnPartialReads() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        loseResponse = true
        local.addSongToPlaylist(id, song(3))
        withTimeout(10_000L) {
            manager.runtimeStates.first { it[id]?.lastResult?.hasFailures == true }
        }
        assertEquals(listOf(3L), sent)
        local.removeSongFromPlaylist(id, song(3))
        complete = false
        syncSettled(id)
        assertEquals(setOf(1L, 2L), ids())
        complete = true
        repeat(2) { syncSettled(id) }
        assertEquals(setOf(1L, 2L), ids())
        assertEquals(listOf(3L), sent)
        assertTrue(records.pending(id).isEmpty())
        assertTrue(records.waiting(id).isEmpty())
    }

    @Test
    fun independentFullReadClearsStaleProtectionAfterFailedReadback() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        onWrite = { failRead = true }
        local.addSongToPlaylist(id, song(3))
        withTimeout(10_000L) {
            manager.runtimeStates.first { it[id]?.lastResult?.hasFailures == true }
        }
        assertEquals(listOf(3L), sent)
        local.removeSongFromPlaylist(id, song(3))
        remote.remove(3L)
        failRead = false
        complete = false
        syncSettled(id)
        assertTrue(records.waiting(id).isNotEmpty())
        complete = true
        syncSettled(id)
        assertTrue(records.waiting(id).isEmpty())
        remote += 3L
        assertEquals(1, syncSettled(id).addedCount)
        assertEquals(setOf(1L, 2L, 3L), ids())
    }

    @Test
    fun sameRoundReadbackCannotExpireUndoProtection() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        onWrite = { local.removeSongFromPlaylist(id, song(3)) }
        delayVisibility = true
        local.addSongToPlaylist(id, song(3))
        withTimeout(10_000L) {
            manager.runtimeStates.first { it[id]?.lastResult?.hasFailures == true }
        }
        assertTrue(records.waiting(id).isNotEmpty())
        delayVisibility = false
        syncSettled(id)
        assertEquals(setOf(1L, 2L), ids())
        assertTrue(records.waiting(id).isEmpty())
    }

    @Test
    fun anEarlierWriteCannotExpireProtectionForANewMembershipOfTheSameSong() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        val link = checkNotNull(records.link(id))
        records.settle(id, link, setOf("3:device:1"))
        val previousWrites = records.previousWrites(id)
        assertEquals(1, previousWrites.size)
        records.settle(id, link, setOf("3:device:2"))
        val plan = computePlaylistSourceReconcilePlan(emptyList(), emptyList(), emptyMap(), emptyMap())
        records.rememberShared(id, emptyList(), source.sourceKey, plan, previousWrites)
        assertEquals(1, records.waiting(id).size)
        records.rememberShared(id, emptyList(), source.sourceKey, plan, records.previousWrites(id))
        assertTrue(records.waiting(id).isEmpty())
    }

    @Test
    fun aBatchCannotUseAnEarlierConfirmedRemovalAfterAnotherPlaylistUploads() = runBlocking {
        remote += 9L
        val first = local.createPlaylistWithSongs("First", listOf(song(1)))
        manager.saveConfigAndSync(first.id, true, listOf(source, other))
        val target = bind()
        assertTrue(manager.setNeteaseTarget(target, 50L, true))
        remote.remove(9L)
        var confirmations = 0
        var uploaded: SongItem? = null
        fun currentSong() = local.playlists.value.first { it.id == target }.songs.find { it.id == 3L }
        beforeRead = { reading ->
            if (reading.playlistId == first.id && reading.remoteId == source.remoteId) confirmations++
            if (reading.playlistId == first.id && reading.remoteId == other.remoteId) {
                assertEquals(2, confirmations)
                local.addSongToPlaylist(target, song(3))
                withTimeout(10_000L) {
                    manager.runtimeStates.first { it[target]?.lastResult?.removedCount == 1 }
                }
                syncSettled(target)
                uploaded = checkNotNull(currentSong())
            }
        }
        val results = manager.syncAllAutoEnabled("test", forceRefresh = true)
        assertEquals(listOf(first.id, target), results.map { it.playlistId })
        assertEquals(listOf(3L), sent)
        assertEquals(checkNotNull(uploaded), currentSong())
        assertEquals(0, results.last().removedCount)
    }

    @Test
    fun confirmedAbsenceAfterFailedUploadAllowsLaterCloudAdditions() = runBlocking {
        val id = bind()
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        writable = false
        local.addSongToPlaylist(id, song(3))
        withTimeout(10_000L) {
            manager.runtimeStates.first { it[id]?.lastResult?.hasFailures == true }
        }
        local.removeSongFromPlaylist(id, song(3))
        syncSettled(id)
        remote += 3L
        syncSettled(id)
        assertEquals(setOf(1L, 2L, 3L), ids())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun ownershipIsRequiredAndStoppingSyncRevokesTheLink() = runBlocking {
        val id = bind()
        writable = false
        assertFalse(manager.setNeteaseTarget(id, 50L, true))
        assertNull(records.link(id))
        writable = true
        assertTrue(manager.setNeteaseTarget(id, 50L, true))
        manager.setAutoSyncEnabled(id, false)
        assertNull(records.link(id))
        local.addSongToPlaylist(id, song(3))
        remote.clear()
        remote += 6L
        manager.setAutoSyncEnabled(id, true)
        assertEquals(setOf(1L, 2L, 3L, 6L), ids())
        assertTrue(sent.isEmpty())
    }
}
