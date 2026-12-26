package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.ConflictResolution
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetRemoteSnapshot
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.runtime.dataset.readForTest
import org.junit.After
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncSystemPlaylist
import moe.ouom.neriplayer.data.sync.SyncCoordinator
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SyncSessionTest {
    private val directory = kotlin.io.path.createTempDirectory("sync-session-test").toFile()
    private val store = FileSyncPlaybackDatasetStore(directory)
    private val local = MemoryStore(store)
    private val backend = MemoryBackend(store)
    @After fun releaseStaging() { directory.deleteRecursively() }
    private val session = SyncSession(
        local = local,
        datasetStore = store,
        merger = SyncDataMerger(Messages, nowMs = { 500L }),
        noChangeMessage = "unchanged",
        initialUploadMessage = "initial",
        inProgressError = { IllegalStateException("busy") },
        nowMs = { 900L },
        deferredMessage = "pending"
    )

    @Test
    fun `initial upload persists remote version and sync time`() = runTest {
        val result = session.execute { backend }.getOrThrow()
        assertEquals("initial", result.message)
        assertEquals(SyncResultMessage.INITIAL_UPLOADED, result.messageKind)
        assertEquals(listOf(7L), backend.data!!.playlists.map { it.id })
        assertEquals(2, backend.savedVersion)
        assertEquals(900L, backend.savedTime)
        assertEquals(900L, backend.completedTime)
        assertTrue(local.remoteChanged)
        assertEquals(0, backend.followUps)
    }

    @Test
    fun `unchanged existing remote avoids uploading timestamp only differences`() = runTest {
        backend.data = local.data.copy(deviceId = "remote", lastModified = 1234L)
        backend.firstSync = false
        val result = session.execute { backend }.getOrThrow()
        assertEquals("unchanged", result.message)
        assertEquals(SyncResultMessage.NO_CHANGE, result.messageKind)
        assertEquals(1, backend.version)
        assertFalse(local.remoteChanged)
        assertEquals(900L, backend.savedTime)
        assertEquals(900L, backend.completedTime)
    }

    @Test
    fun `unchanged remote records completion while a new playback revision awaits follow up`() = runTest {
        backend.data = local.data.copy()
        backend.firstSync = false
        backend.lastSyncTime = 50L
        backend.savedTime = 50L
        backend.savedVersion = 1
        local.acceptApply = false

        assertEquals("unchanged", session.execute { backend }.getOrThrow().message)

        assertEquals(1, backend.version)
        assertEquals(1, backend.savedVersion)
        assertEquals(50L, backend.savedTime)
        assertEquals(900L, backend.completedTime)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `local apply errors do not record a completed sync`() = runTest {
        val error = IOException("local persistence failed")
        local.onApply = { throw error }

        assertSame(error, session.execute { backend }.exceptionOrNull())

        assertEquals(null, backend.savedVersion)
        assertEquals(null, backend.savedTime)
        assertEquals(null, backend.completedTime)
    }

    @Test
    fun `a configuration change rejecting completion does not report sync success`() = runTest {
        backend.acceptCompletedTime = false

        val result = session.execute { backend }.getOrThrow()

        assertFalse(result.success)
        assertEquals("pending", result.message)
        assertEquals(SyncResultMessage.LOCAL_CHANGES_PENDING, result.messageKind)
        assertEquals(null, backend.completedTime)
    }

    @Test
    fun `changed remote is applied even when upload is unnecessary`() = runTest {
        backend.data = local.data.copy()
        backend.firstSync = false
        backend.changed = true
        val result = session.execute { backend }.getOrThrow()
        assertEquals("merged", result.message)
        assertEquals(SyncResultMessage.MERGED, result.messageKind)
        assertEquals(1, backend.version)
        assertTrue(local.remoteChanged)
    }

    @Test
    fun `legacy format is uploaded even if metadata is unchanged`() = runTest {
        backend.data = local.data.copy()
        backend.firstSync = false
        backend.migration = true
        session.execute { backend }.getOrThrow()
        assertEquals(2, backend.version)
        assertEquals(900L, backend.savedTime)
    }

    @Test
    fun `legacy playlist order migration requires an upload`() = runTest {
        backend.data = local.data.copy(playlists = listOf(SyncPlaylist(id = 7L, name = "local")))
        backend.firstSync = false
        session.execute { backend }.getOrThrow()
        assertEquals(2, backend.version)
        assertEquals(1, backend.data!!.playlists.single().songOrderVersion)
    }

    @Test
    fun `local edit during fetch prevents stale upload and schedules a follow up`() = runTest {
        backend.onFetch = { local.epoch++ }
        val result = session.execute { backend }.getOrThrow()
        assertFalse(result.success)
        assertEquals("pending", result.message)
        assertEquals(1, backend.version)
        assertEquals(0, local.applied)
        assertEquals(1, backend.followUps)
        assertEquals(null, backend.savedVersion)
        assertEquals(null, backend.savedTime)
        assertEquals(null, backend.completedTime)
    }

    @Test
    fun `a confirmed migration publishes what changed while the old archive was read`() = runTest {
        backend.data = local.data.copy()
        backend.firstSync = false
        backend.migration = true
        backend.onFetch = { local.epoch++; local.data = local.data.copy(recentPlays = listOf(history(1L))) }

        val result = session.execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertEquals(2, backend.version)
        assertEquals(listOf(1L), backend.data!!.recentPlays.map { it.songId })
        assertEquals(1, local.applied)
        assertEquals(900L, backend.savedTime)
        assertEquals(0, backend.followUps)
    }

    @Test
    fun `a playlist restored while the old archive was read is not published as deleted`() = runTest {
        // 第二首是另一台设备在上次同步之后加的，误发布删除记录就找不回来了
        val original = playlist(100, song(1), song(2).copy(addedAt = 90))
        setPlaylists(playlist(200).copy(isDeleted = true), original)
        backend.migration = true
        backend.onFetch = { local.epoch++; local.data = SyncData(playlists = listOf(playlist(300, song(1)))) }

        session.execute { backend }.getOrThrow()

        assertFalse(backend.data!!.playlists.single().isDeleted)
        assertEquals(setOf(1L, 2L), backend.data!!.playlists.single().songs.map { it.id }.toSet())
        assertEquals(setOf(1L, 2L), local.data.playlists.single().songs.map { it.id }.toSet())
    }

    @Test
    fun `a playlist restored while merging is never published as deleted`() = runTest {
        setPlaylists(playlist(200).copy(isDeleted = true), playlist(100, song(1), song(2).copy(addedAt = 90)))
        backend.migration = true
        backend.onFetch = { backend.onFetch = {}; local.epoch++ }
        var snapshots = 0
        local.onSnapshot = {
            // 第二份是合并用的，取完之后用户才撤销删除
            if (++snapshots == 2) { local.epoch++; local.data = SyncData(playlists = listOf(playlist(300, song(1)))) }
        }

        val result = session.execute { backend }.getOrThrow()

        assertFalse(result.success)
        assertEquals(1, backend.version)
        assertEquals(1, backend.followUps)
        assertTrue(requestedSession().execute { backend }.getOrThrow().success)
        assertFalse(backend.data!!.playlists.single().isDeleted)
        assertEquals(setOf(1L, 2L), backend.data!!.playlists.single().songs.map { it.id }.toSet())
        assertEquals(setOf(1L, 2L), local.data.playlists.single().songs.map { it.id }.toSet())
    }

    @Test
    fun `a playlist restored during the last check is never published as deleted`() = runTest {
        setPlaylists(playlist(200).copy(isDeleted = true), playlist(100, song(1), song(2).copy(addedAt = 90)))
        backend.migration = true
        backend.onFetch = { backend.onFetch = {}; local.epoch++ }
        var snapshots = 0
        local.onSnapshot = {
            when (++snapshots) {
                2 -> local.epoch++
                // 复核用的这份读完歌单之后，用户才撤销删除
                3 -> { local.epoch++; local.data = SyncData(playlists = listOf(playlist(300, song(1)))) }
            }
        }

        assertFalse(session.execute { backend }.getOrThrow().success)
        assertEquals(1, backend.version)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `an upgrade is not published while local data never stays still`() = runTest {
        backend.data = local.data.copy()
        backend.migration = true
        local.onSnapshot = { local.epoch++ }

        val result = session.execute { backend }.getOrThrow()

        assertFalse(result.success)
        assertEquals(SyncResultMessage.LOCAL_CHANGES_PENDING, result.messageKind)
        assertEquals(1, backend.version)
    }

    @Test
    fun `statistics written while the old archive was read are captured again`() = runTest {
        backend.data = local.data.copy()
        backend.migration = true
        backend.onFetch = { local.playbackCurrent = false }
        var snapshots = 0
        local.onSnapshot = { snapshots++; local.playbackCurrent = true }

        assertTrue(session.execute { backend }.getOrThrow().success)

        assertEquals(2, snapshots)
        assertEquals(1, local.applied)
    }

    @Test
    fun `a snapshot taken while history is being written is tried again`() = runTest {
        var snapshots = 0
        local.onSnapshot = { if (++snapshots == 1) throw IOException("uncommitted") }

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertEquals(2, snapshots)
        assertEquals(1, local.applied)
    }

    @Test
    fun `local data that cannot be read reports the original error`() = runTest {
        val error = IOException("broken")
        var snapshots = 0
        local.onSnapshot = { snapshots++; throw error }

        assertSame(error, session.execute { backend }.exceptionOrNull())
        assertEquals(3, snapshots)

        snapshots = 0
        local.onSnapshot = { snapshots++; local.initialized = false; throw error }
        assertSame(error, session.execute { backend }.exceptionOrNull())
        assertEquals(1, snapshots)
    }

    @Test
    fun `a confirmed migration is published when only play records arrive while merging`() = runTest {
        backend.data = local.data.copy()
        backend.firstSync = false
        backend.migration = true
        backend.onFetch = { local.epoch++ }
        var snapshots = 0
        local.onSnapshot = {
            if (++snapshots == 2) { local.epoch++; local.data = local.data.copy(recentPlays = listOf(history(1L))) }
        }

        val result = session.execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertEquals(2, backend.version)
        assertEquals(900L, backend.completedTime)
        assertEquals(0, local.applied)
        assertEquals(null, backend.savedVersion)
        assertEquals(null, backend.savedTime)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `a remote that no longer needs migration waits for the next sync after a local change`() = runTest {
        backend.data = local.data.copy(playlists = emptyList())
        backend.firstSync = false
        backend.migration = true
        // 第一次发布撞上另一台设备刚完成的升级，重新读到的远端已是当前版本
        backend.onUpload = { local.epoch++; throw Conflict() }

        val result = session.execute { backend }.getOrThrow()

        assertFalse(result.success)
        assertEquals(SyncResultMessage.LOCAL_CHANGES_PENDING, result.messageKind)
        assertEquals(1, backend.version)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `a requested sync waits for the running one instead of failing`() = runTest {
        assertTrue(SyncCoordinator.tryLock())
        val requested = async { requestedSession().execute { backend } }
        try {
            runCurrent()
            assertFalse(requested.isCompleted)
            assertEquals(1, backend.version)
        } finally {
            SyncCoordinator.unlock()
        }

        assertTrue(requested.await().getOrThrow().success)
        assertEquals(2, backend.version)
        assertTrue("同步结束后要放开互斥", SyncCoordinator.tryLock())
        SyncCoordinator.unlock()
    }

    @Test
    fun `a requested sync stops waiting after two minutes`() = runTest {
        assertTrue(SyncCoordinator.tryLock())
        try {
            val requested = async { requestedSession().execute { backend } }
            advanceTimeBy(119_999L)
            assertFalse(requested.isCompleted)
            assertEquals("busy", requested.await().exceptionOrNull()?.message)
            assertEquals(1, backend.version)
            assertFalse("放弃等待不能放开别人的互斥", SyncCoordinator.tryLock())
        } finally {
            SyncCoordinator.unlock()
        }
        assertTrue(SyncCoordinator.tryLock())
        SyncCoordinator.unlock()
    }

    @Test
    fun `a requested sync brings in remote data after a change during the upload`() = runTest {
        local.data = SyncData(playlists = listOf(playlist(60, song(1))))
        backend.firstSync = false
        backend.migration = true
        backend.data = SyncData(playlists = listOf(playlist(70, song(1)), playlist(70, song(2)).copy(id = 8, name = "remote")))
        backend.onUpload = { backend.onUpload = {}; backend.migration = false; local.epoch++ }

        val result = requestedSession().execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertFalse(result.messageKind == SyncResultMessage.LOCAL_CHANGES_PENDING)
        assertEquals(setOf(7L, 8L), local.data.playlists.map { it.id }.toSet())
        assertEquals(1, local.applied)
        assertEquals(900L, backend.savedTime)
        assertEquals("已经跟上就不用再排后续同步", 0, backend.followUps)
    }

    @Test
    fun `a requested sync says so when local data never stays still`() = runTest {
        var fetches = 0
        backend.onFetch = { fetches++ }
        backend.onUpload = { local.epoch++ }
        backend.migration = true

        val result = requestedSession().execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertEquals("pending", result.message)
        assertEquals(SyncResultMessage.LOCAL_CHANGES_PENDING, result.messageKind)
        assertEquals(3, fetches)
        assertEquals(0, local.applied)
        assertEquals("几轮合起来只排一次后续同步", 1, backend.followUps)
    }

    @Test
    fun `a failed catch up does not turn a published upgrade into a failure`() = runTest {
        backend.migration = true
        backend.onUpload = { local.epoch++; backend.fetchError = IOException("offline") }

        val result = requestedSession().execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertEquals(SyncResultMessage.LOCAL_CHANGES_PENDING, result.messageKind)
        assertEquals(2, backend.version)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `a requested upgrade writes local data again after an error behind the upload`() = runTest {
        backend.migration = true
        backend.onUpload = { backend.migration = false }
        local.onApply = { local.onApply = {}; throw IOException("busy") }

        val result = requestedSession().execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertFalse(result.messageKind == SyncResultMessage.LOCAL_CHANGES_PENDING)
        assertEquals(2, backend.version)
        assertEquals(2, local.applied)
        assertEquals(900L, backend.savedTime)
        assertEquals(0, backend.followUps)
    }

    @Test
    fun `cancelling behind the upload is passed on`() = runTest {
        local.onApply = { throw CancellationException("cancelled") }

        val error = try { requestedSession().execute { backend }.exceptionOrNull() } catch (cancelled: CancellationException) { cancelled }

        assertEquals("cancelled", error?.message)
        assertEquals(1, local.applied)
    }

    @Test
    fun `a catch up that throws does not turn a published upgrade into a failure`() = runTest {
        backend.migration = true
        backend.onUpload = { local.epoch++; local.onSnapshot = { throw IOException("disk") } }

        val result = requestedSession().execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertEquals(SyncResultMessage.LOCAL_CHANGES_PENDING, result.messageKind)
    }

    @Test
    fun `cancelling a catch up is passed on and leaves the rest to the background`() = runTest {
        backend.migration = true
        backend.onUpload = { local.epoch++; backend.onFetch = { throw CancellationException("cancelled") } }

        val error = try { requestedSession().execute { backend }.exceptionOrNull() } catch (cancelled: CancellationException) { cancelled }

        assertEquals("cancelled", error?.message)
        assertEquals(1, backend.followUps)
        assertTrue(SyncCoordinator.tryLock())
        SyncCoordinator.unlock()
    }

    @Test
    fun `reading an unchanged cloud does not hide the later upload failure`() = runTest {
        val error = IOException("forbidden")
        backend.data = local.data.copy()
        backend.firstSync = false
        local.acceptApply = false
        backend.onUpload = { throw error }
        local.onApply = { local.data = local.data.copy(recentPlays = listOf(history(1L))) }

        assertSame(error, requestedSession().execute { backend }.exceptionOrNull())
        assertEquals(1, backend.version)
    }

    @Test
    fun `a catch up stopped by another change does not hide the published upgrade`() = runTest {
        backend.migration = true
        backend.onUpload = {
            backend.migration = false
            backend.data = null
            local.epoch++
            local.onSnapshot = { local.epoch++ }
        }

        val result = requestedSession().execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertEquals(SyncResultMessage.LOCAL_CHANGES_PENDING, result.messageKind)
        assertEquals(2, backend.version)
    }

    @Test
    fun `a requested sync that never got published reports the later failure`() = runTest {
        val error = IOException("offline")
        backend.data = local.data.copy(playlists = emptyList())
        local.onSnapshot = { local.epoch++; if (local.epoch > 11L) backend.fetchError = error }

        assertSame(error, requestedSession().execute { backend }.exceptionOrNull())
        assertEquals(1, backend.version)
    }

    @Test
    fun `cancelling a waiting sync leaves the running one alone`() = runTest {
        assertTrue(SyncCoordinator.tryLock())
        try {
            val requested = async { requestedSession().execute { backend } }
            runCurrent()
            requested.cancelAndJoin()
            assertEquals(1, backend.version)
            assertFalse("取消等待不能放开别人的互斥", SyncCoordinator.tryLock())
        } finally {
            SyncCoordinator.unlock()
        }
        assertTrue(SyncCoordinator.tryLock())
        SyncCoordinator.unlock()
    }

    @Test
    fun `local edit during upload preserves current local state`() = runTest {
        backend.onUpload = { local.epoch++; local.data = SyncData(deviceId = "edited") }
        session.execute { backend }.getOrThrow()
        assertEquals("edited", local.data.deviceId)
        assertEquals(0, local.applied)
        assertEquals(null, backend.savedVersion)
        assertEquals(null, backend.savedTime)
        assertEquals(900L, backend.completedTime)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `rejected local apply keeps remote version and sync time pending`() = runTest {
        local.acceptApply = false
        session.execute { backend }.getOrThrow()
        assertEquals(1, local.applied)
        assertEquals(null, backend.savedVersion)
        assertEquals(null, backend.savedTime)
        assertEquals(900L, backend.completedTime)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `local edit after apply schedules another sync`() = runTest {
        local.onApply = { local.epoch++ }
        session.execute { backend }.getOrThrow()
        assertEquals(null, backend.savedVersion)
        assertEquals(null, backend.savedTime)
        assertEquals(900L, backend.completedTime)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `rejected application retries unchanged remote version and learns missing history`() = runTest {
        val first = history(1L)
        val second = history(2L)
        local.data = local.data.copy(recentPlays = listOf(first))
        local.guardHistory = true
        local.acceptApply = false
        backend.firstSync = false
        backend.compareSavedVersion = true
        backend.savedVersion = 1
        backend.lastSyncTime = 50L
        backend.version = 2
        backend.data = local.data.copy(recentPlays = listOf(second, first))

        session.execute { backend }.getOrThrow()

        assertEquals(1, backend.savedVersion)
        assertEquals(null, backend.savedTime)
        assertEquals(listOf(1L), local.data.recentPlays.map { it.songId })
        assertEquals(2, backend.version)
        assertEquals(1, backend.followUps)
        local.acceptApply = true

        session.execute { backend }.getOrThrow()

        assertEquals(2, backend.version)
        assertEquals(listOf(true, true), local.remoteChangeFlags)
        assertEquals(listOf(2L, 1L), local.data.recentPlays.map { it.songId })
        assertEquals(2, backend.savedVersion)
        assertEquals(900L, backend.savedTime)
        assertEquals(1, backend.followUps)
    }

    @Test
    fun `first sync with nonempty local history applies additional remote identities`() = runTest {
        val first = history(1L)
        val second = history(2L)
        local.data = local.data.copy(recentPlays = listOf(first))
        local.guardHistory = true
        backend.compareSavedVersion = true
        backend.data = local.data.copy(recentPlays = listOf(second, first))

        session.execute { backend }.getOrThrow()

        assertEquals(1, backend.version)
        assertEquals(listOf(true), local.remoteChangeFlags)
        assertEquals(listOf(2L, 1L), local.data.recentPlays.map { it.songId })
        assertEquals(1, backend.savedVersion)
        assertEquals(900L, backend.savedTime)
        assertEquals(0, backend.followUps)
    }

    @Test
    fun `acknowledged unchanged history retains normal no change behavior`() = runTest {
        local.data = local.data.copy(recentPlays = listOf(history(2L), history(1L)))
        local.guardHistory = true
        backend.firstSync = false
        backend.compareSavedVersion = true
        backend.savedVersion = backend.version
        backend.data = local.data.copy()

        assertEquals("unchanged", session.execute { backend }.getOrThrow().message)

        assertEquals(1, backend.version)
        assertEquals(listOf(false), local.remoteChangeFlags)
        assertEquals(listOf(2L, 1L), local.data.recentPlays.map { it.songId })
        assertEquals(900L, backend.savedTime)
        assertEquals(0, backend.followUps)
    }

    @Test
    fun `conflict refetch merges latest remote before retrying`() = runTest {
        backend.onUpload = {
            backend.onUpload = {}
            backend.data = SyncData(playlists = listOf(SyncPlaylist(id = 8L, name = "remote")))
            backend.version = 3
            throw Conflict()
        }
        assertEquals("merged", session.execute { backend }.getOrThrow().message)
        assertEquals(setOf(7L, 8L), backend.data!!.playlists.map { it.id }.toSet())
        assertEquals(4, backend.savedVersion)
        assertTrue(local.remoteChanged)
    }

    @Test
    fun `download error is reported without local writes`() = runTest {
        val error = IOException("invalid remote")
        backend.fetchError = error
        assertSame(error, session.execute { backend }.exceptionOrNull())
        assertSame(error, backend.lastError)
        assertEquals(0, local.applied)
        assertEquals(null, backend.savedVersion)
        assertEquals(null, backend.completedTime)
    }

    @Test
    fun `upload error is reported without local writes`() = runTest {
        val error = IOException("offline")
        backend.onUpload = { throw error }
        assertSame(error, session.execute { backend }.exceptionOrNull())
        assertSame(error, backend.lastError)
        assertEquals(0, local.applied)
        assertEquals(null, backend.completedTime)
    }

    @Test
    fun `uninitialized local data never opens backend`() = runTest {
        local.initialized = false
        var opened = false
        assertTrue(session.execute { opened = true; backend }.isFailure)
        assertFalse(opened)
    }

    @Test
    fun `busy coordinator prevents overlapping backend work`() = runTest {
        assertTrue(SyncCoordinator.tryLock())
        try {
            assertEquals("busy", session.execute { backend }.exceptionOrNull()?.message)
            assertEquals(null, backend.data)
        } finally {
            SyncCoordinator.unlock()
        }
    }

    @Test
    fun `backend configuration failure releases coordinator`() = runTest {
        val error = IllegalStateException("missing config")
        assertSame(error, session.execute<Int> { throw error }.exceptionOrNull())
        assertTrue(session.execute { backend }.isSuccess)
    }

    @Test
    fun `cancellation propagates and releases coordinator`() = runTest {
        backend.onFetch = { throw CancellationException("cancelled") }
        try {
            session.execute { backend }
            throw AssertionError("cancellation was swallowed")
        } catch (error: CancellationException) {
            assertEquals("cancelled", error.message)
        }
        assertEquals(0, local.applied)
        assertEquals(null, backend.lastError)
        assertEquals(null, backend.completedTime)
        backend.onFetch = {}
        assertTrue(session.execute { backend }.isSuccess)
    }

    @Test
    fun `remote additions published after the fetch survive the next local edit`() = runTest {
        verifyDelayedPublication(60L)
    }

    @Test
    fun `offline additions older than the checkpoint survive delayed publication and replay`() = runTest {
        verifyDelayedPublication(40L)
    }

    private suspend fun verifyDelayedPublication(addedAt: Long) {
        var now = 50L
        val clockedSession = SyncSession(
            local = local,
            datasetStore = store,
            merger = SyncDataMerger(Messages, nowMs = { now }),
            noChangeMessage = "unchanged",
            initialUploadMessage = "initial",
            inProgressError = { IllegalStateException("busy") },
            nowMs = { now },
            deferredMessage = "pending"
        )
        val x = SyncSong(id = 1L, name = "x", album = "netease", addedAt = 10L)
        val shared = SyncPlaylist(id = 7L, name = "local", songs = listOf(x), modifiedAt = 10L, songOrderVersion = 1)
        local.data = SyncData(playlists = listOf(shared))
        backend.data = local.data.copy(deviceId = "remote")
        backend.firstSync = false
        backend.lastSyncTime = 10L
        backend.onFetch = { now = 100L }

        assertTrue(clockedSession.execute { backend }.getOrThrow().success)
        assertEquals(50L, backend.savedTime)
        assertEquals(100L, backend.completedTime)

        val y = SyncSong(id = 2L, name = "y", album = "netease", addedAt = addedAt)
        backend.data = backend.data!!.copy(playlists = listOf(shared.copy(songs = listOf(x, y), modifiedAt = addedAt)))
        backend.version++
        backend.changed = true
        backend.lastSyncTime = backend.savedTime!!
        val z = SyncSong(id = 3L, name = "z", album = "netease", addedAt = 110L)
        local.data = local.data.copy(playlists = listOf(shared.copy(songs = listOf(x, z), modifiedAt = 110L)))
        local.epoch++
        now = 120L
        backend.onFetch = {}

        val result = clockedSession.execute { backend }.getOrThrow()

        assertTrue(result.success)
        assertEquals(setOf(1L, 2L, 3L), local.data.playlists.single().songs.map { it.id }.toSet())
        assertEquals(setOf(1L, 2L, 3L), backend.data!!.playlists.single().songs.map { it.id }.toSet())
        assertEquals(1, result.songsAdded)
        assertEquals(1, result.playlistsUpdated)
        val published = backend.version
        backend.changed = false
        backend.lastSyncTime = backend.savedTime!!
        clockedSession.execute { backend }.getOrThrow()
        assertEquals(published, backend.version)
        assertEquals(listOf(1L, 3L, 2L), local.data.playlists.single().songs.map { it.id })
    }

    @Test
    fun `an offline local addition survives a newer remote edit`() = runTest {
        setPlaylists(playlist(40, song(1), song(2)), playlist(110, song(1), song(3)))

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(1, 3, 2)
    }

    @Test
    fun `a conflict refetch considers the new version even when its edit predates the checkpoint`() = runTest {
        setPlaylists(playlist(110, song(1), song(3)), playlist(10, song(1)))
        backend.changed = false
        backend.onUpload = {
            backend.onUpload = {}
            backend.data = SyncData(playlists = listOf(playlist(40, song(1), song(2))))
            backend.version++
            throw Conflict()
        }

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(1, 3, 2)
    }

    @Test
    fun `an old removal from a different song cannot cancel a newer legacy clear`() = runTest {
        setPlaylists(playlist(40, song(1)), playlist(110))
        backend.data = backend.data!!.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 9, "netease", deletedAt = 35)
        ))
        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds()
    }

    @Test
    fun `a deletion from the opposite device cannot stand in for a local clear`() = runTest {
        setPlaylists(playlist(110), playlist(40, song(1)))
        backend.data = backend.data!!.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 9, "netease", deletedAt = 110)
        ))
        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds()
    }

    @Test
    fun `a legacy removal against an acknowledged version still replaces the previous membership`() = runTest {
        setPlaylists(playlist(110, song(1), song(3)), playlist(40, song(1), song(2)))
        backend.changed = false

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(1, 3)
    }

    @Test
    fun `only the observed membership is removed when an offline device adds the song again`() = runTest {
        val old = SyncCausalToken("B", 1)
        val fresh = SyncCausalToken("B", 2)
        val y = song(2).copy(syncMembershipTokens = listOf(old, fresh))
        setPlaylists(playlist(110, song(1), song(3)), playlist(40, song(1), y, song(4)))
        local.data = local.data.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 2, "netease", deletedAt = 110, removedMembershipTokens = listOf(old)),
            SyncPlaylistSongDeletion(7, 4, "netease", deletedAt = 110)
        ))

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(1, 3, 2)
        assertEquals(listOf(fresh), local.data.playlists.single().songs.last().syncMembershipTokens)
        assertEquals(local.data.playlistSongDeletions, backend.data!!.playlistSongDeletions)
    }

    @Test
    fun `a clear with explicit removals does not erase a delayed legacy addition`() = runTest {
        setPlaylists(playlist(110), playlist(40, song(1), song(2)))
        local.data = local.data.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 1, "netease", deletedAt = 110)
        ))

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(2)
    }

    @Test
    fun `renaming an explicitly cleared playlist still preserves a delayed addition`() = runTest {
        setPlaylists(playlist(110).copy(name = "renamed"), playlist(40, song(1), song(2)))
        local.data = local.data.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 1, "netease", deletedAt = 100)
        ))

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(2)
    }

    @Test
    fun `a remote rename after a clear cannot remove an unseen local song`() = runTest {
        setPlaylists(playlist(40, song(2)), playlist(110).copy(name = "new"))
        backend.data = backend.data!!.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 1, "netease", deletedAt = 100)
        ))

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(2)
    }

    @Test
    fun `a remote clear removes only matching legacy members before an offline local addition`() = runTest {
        setPlaylists(playlist(40, song(1), song(2)), playlist(110))
        backend.data = backend.data!!.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 1, "netease", deletedAt = 110)
        ))

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds(2)
    }

    @Test
    fun `an empty legacy replacement without removal records still clears an unmarked list`() = runTest {
        setPlaylists(playlist(40, song(1), song(2)), playlist(110))

        assertTrue(session.execute { backend }.getOrThrow().success)
        assertMemberIds()
    }

    @Test
    fun `a pending rename leaves a simultaneous legacy clear intact`() = runTest {
        setPlaylists(playlist(75, song(1)).copy(name = "A"), playlist(110).copy(name = "B"))
        backend.data = backend.data!!.copy(playlistSongDeletions = listOf(
            SyncPlaylistSongDeletion(7, 9, "netease", deletedAt = 35)
        ))
        val result = session.execute { backend }.getOrThrow()
        assertEquals("B", result.pendingRenames.single().remotePlaylistName)
        assertNames("A", "B")
        assertMemberIds()
        assertEquals(1, backend.version)
    }

    @Test
    fun `two pending names are preserved without a write even on later no change sessions`() = runTest {
        setPlaylists(playlist(110).copy(name = "A"), playlist(105).copy(name = "B"))

        repeat(2) {
            val result = session.execute { backend }.getOrThrow()
            assertEquals(ConflictResolution.MANUAL_REQUIRED, result.conflicts.single().resolution)
            assertNames("A", "B")
            assertEquals(1, backend.version)
            acknowledgeSession()
        }
    }

    @Test
    fun `a song edit syncs while the two names stay pending until an explicit rename`() = runTest {
        setPlaylists(playlist(110, song(1)).copy(name = "A"), playlist(105, song(2)).copy(name = "B"))
        session.execute { backend }.getOrThrow()
        assertNames("A", "B")
        assertMemberIds(1, 2)
        acknowledgeSession()

        local.data = SyncData(playlists = listOf(playlist(950, song(1), song(2), song(3)).copy(name = "A")))
        val result = session.execute { backend }.getOrThrow()
        assertEquals(ConflictResolution.MANUAL_REQUIRED, result.conflicts.single().resolution)
        assertNames("A", "B")
        assertMemberIds(1, 2, 3)
        acknowledgeSession()

        local.data = local.data.copy(playlists = listOf(local.data.playlists.single().copy(name = "C")))
        session.execute { backend }.getOrThrow()
        assertNames("C", "C")
        acknowledgeSession()
        assertEquals(SyncResultMessage.NO_CHANGE, session.execute { backend }.getOrThrow().messageKind)
    }

    @Test
    fun `a delayed remote rename is independent of a local song change`() = runTest {
        setPlaylists(playlist(10), playlist(10))
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        backend.changed = true
        local.data = SyncData(playlists = listOf(playlist(950, song(1))))
        backend.data = SyncData(playlists = listOf(playlist(40).copy(name = "new")))

        session.execute { backend }.getOrThrow()
        assertNames("new", "new")
        assertMemberIds(1)
    }

    @Test
    fun `the session uses the name checkpoint for the target it started fetching`() = runTest {
        setPlaylists(playlist(10), playlist(10))
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        local.data = SyncData(playlists = listOf(playlist(950, song(1))))
        backend.data = SyncData(playlists = listOf(playlist(40).copy(name = "remote")))
        backend.changed = true
        backend.onFetch = { backend.playlistCheckpointData = null }
        session.execute { backend }.getOrThrow()
        assertNames("remote", "remote")
    }

    @Test
    fun `a newer local song title and a remote addition survive publication and replay`() = runTest {
        val track = song(1).copy(syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION)
        val original = playlist(20, track)
        setPlaylists(original, original)
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        local.data = SyncData(playlists = listOf(playlist(950, track.copy(customName = "edited"))))
        backend.changed = true
        backend.data = SyncData(playlists = listOf(playlist(930, track, song(2))))
        session.execute { backend }.getOrThrow()
        val published = backend.version
        acknowledgeSession()
        session.execute { backend }.getOrThrow()
        assertMemberIds(1, 2)
        assertEquals("edited", local.data.playlists.single().songs.first().customName)
        assertEquals("edited", backend.data!!.playlists.single().songs.first().customName)
        assertEquals(published, backend.version)
    }

    @Test
    fun `a partial legacy removal is not reinserted from an unchanged local copy`() = runTest {
        val original = playlist(20, song(1), song(2))
        setPlaylists(original, original)
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        backend.changed = true
        backend.data = SyncData(playlists = listOf(playlist(950, song(1))))
        val version = backend.version
        val result = session.execute { backend }.getOrThrow()
        assertMemberIds(1)
        assertEquals(1, result.songsRemoved)
        assertEquals(version, backend.version)
    }

    @Test
    fun `a remote title change cannot undo a local legacy removal`() = runTest {
        val original = playlist(20, song(1), song(2))
        setPlaylists(original, original)
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        local.data = SyncData(playlists = listOf(playlist(950, song(1))))
        backend.changed = true
        backend.data = SyncData(playlists = listOf(original.copy(name = "other", modifiedAt = 960)))
        session.execute { backend }.getOrThrow()
        assertMemberIds(1)
        assertNames("other", "other")
    }

    @Test
    fun `an edit back to the original title survives a failure after playlist apply`() = runTest {
        setPlaylists(playlist(110).copy(name = "A"), playlist(105).copy(name = "B"))
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        val checkpoint = backend.savedTime
        backend.changed = true
        backend.data = SyncData(playlists = listOf(playlist(950).copy(name = "C")))
        local.rejectAfterPlaylists = true
        session.execute { backend }.getOrThrow()
        assertNames("C", "C")
        assertEquals(checkpoint, backend.savedTime)
        assertEquals(1, backend.followUps)

        local.rejectAfterPlaylists = false
        local.data = SyncData(playlists = listOf(playlist(960).copy(name = "A")))
        local.epoch++
        session.execute { backend }.getOrThrow()
        assertNames("A", "A")
    }

    @Test
    fun `a rename reverted during publication is not undone by a follow up`() = runTest {
        val original = playlist(10, song(1)).copy(name = "A")
        setPlaylists(original, original)
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        local.data = SyncData(playlists = listOf(original.copy(name = "B", modifiedAt = 950)))
        backend.onUpload = {
            backend.onUpload = {}
            local.epoch++
            local.data = SyncData(playlists = listOf(original.copy(modifiedAt = 960)))
        }
        session.execute { backend }.getOrThrow()
        assertNames("A", "B")
        assertEquals(1, backend.followUps)
        backend.changed = true
        session.execute { backend }.getOrThrow()
        assertNames("A", "A")
        assertMemberIds(1)
    }

    @Test
    fun `publishing songs does not acknowledge a remote rename before local apply`() = runTest {
        val original = playlist(10, song(1)).copy(name = "A")
        setPlaylists(original, original)
        session.execute { backend }.getOrThrow()
        acknowledgeSession()
        backend.changed = true
        backend.data = SyncData(playlists = listOf(original.copy(name = "B", modifiedAt = 930)))
        local.data = SyncData(playlists = listOf(playlist(950, song(1), song(2)).copy(name = "A")))
        local.acceptApply = false
        session.execute { backend }.getOrThrow()
        assertNames("A", "B")
        local.acceptApply = true
        session.execute { backend }.getOrThrow()
        assertNames("B", "B")
        assertMemberIds(1, 2)
    }

    @Test
    fun `a remote rename from before checkpoints existed survives an unapplied publication`() = runTest {
        setPlaylists(playlist(40, song(1)).copy(name = "A"), playlist(60, song(1)).copy(name = "B"))
        addSharedPlaylist()
        backend.migration = true
        local.acceptApply = false
        session.execute { backend }.getOrThrow()

        backend.migration = false
        local.acceptApply = true
        assertTrue(session.execute { backend }.getOrThrow().pendingRenames.isEmpty())
        assertEquals("B", local.data.playlists.single { it.id == 7L }.name)
        assertEquals("B", backend.data!!.playlists.single { it.id == 7L }.name)
    }

    @Test
    fun `an unapplied publication does not count as an agreed playlist order`() = runTest {
        setPlaylists(playlist(40), playlist(60).copy(name = "renamed"))
        val other = playlist(40).copy(id = 8, name = "other")
        local.data = local.data.copy(playlists = local.data.playlists + other)
        backend.data = backend.data!!.copy(playlists = listOf(other) + backend.data!!.playlists)
        backend.migration = true
        local.acceptApply = false
        session.execute { backend }.getOrThrow()
        assertEquals(listOf(8L, 7L), backend.data!!.playlists.map { it.id })

        backend.migration = false
        local.acceptApply = true
        session.execute { backend }.getOrThrow()
        assertEquals(listOf(8L, 7L), backend.data!!.playlists.map { it.id })
        assertEquals(listOf(8L, 7L), local.data.playlists.map { it.id })
    }

    @Test
    fun `names changed on both sides before checkpoints existed stay pending after publication`() = runTest {
        setPlaylists(playlist(60, song(1)).copy(name = "A"), playlist(70, song(1)).copy(name = "B"))
        addSharedPlaylist()
        backend.migration = true
        local.acceptApply = false
        assertEquals(1, session.execute { backend }.getOrThrow().pendingRenames.size)

        backend.migration = false
        assertEquals(1, session.execute { backend }.getOrThrow().pendingRenames.size)
        assertEquals("A", local.data.playlists.single { it.id == 7L }.name)
        assertEquals("B", backend.data!!.playlists.single { it.id == 7L }.name)
    }

    @Test
    fun `a malformed checkpoint cannot choose a title and is repaired after apply`() = runTest {
        setPlaylists(playlist(110).copy(name = "private A"), playlist(20).copy(name = "private B"))
        backend.playlistCheckpointData = "{bad"
        local.acceptApply = false
        session.execute { backend }.getOrThrow()
        assertNames("private A", "private B")
        assertEquals("{bad", backend.playlistCheckpointData)

        local.acceptApply = true
        session.execute { backend }.getOrThrow()
        val checkpoint = checkNotNull(backend.playlistCheckpointData)
        assertFalse(checkpoint.contains("private"))
        assertFalse(checkpoint == "{bad")
        acknowledgeSession()
        backend.changed = true
        backend.data = SyncData(playlists = listOf(playlist(20).copy(name = "D")))
        session.execute { backend }.getOrThrow()
        assertNames("D", "D")
    }

    @Test
    fun `a conflict refetch uses the latest remote title for publication`() = runTest {
        setPlaylists(playlist(110, song(1)).copy(name = "A"), playlist(40))
        backend.onUpload = {
            backend.onUpload = {}
            backend.data = SyncData(playlists = listOf(playlist(105, song(2)).copy(name = "B")))
            backend.version++
            throw Conflict()
        }

        session.execute { backend }.getOrThrow()
        assertNames("A", "B")
        assertMemberIds(1, 2)
    }

    private fun acknowledgeSession() {
        backend.changed = false
        backend.lastSyncTime = checkNotNull(backend.savedTime)
    }

    private fun assertNames(left: String, right: String) {
        assertEquals(left, local.data.playlists.single().name)
        assertEquals(right, backend.data!!.playlists.single().name)
    }

    private fun setPlaylists(left: SyncPlaylist, right: SyncPlaylist) {
        local.data = SyncData(playlists = listOf(left))
        backend.firstSync = false
        backend.lastSyncTime = 50L
        backend.changed = true
        backend.data = SyncData(deviceId = "remote", playlists = listOf(right))
    }

    private fun addSharedPlaylist() {
        val shared = playlist(40, song(9)).copy(id = 8, name = "shared")
        local.data = local.data.copy(playlists = local.data.playlists + shared)
        backend.data = backend.data!!.copy(playlists = backend.data!!.playlists + shared)
    }

    private fun requestedSession() = SyncSession(
        local = local, datasetStore = store, merger = SyncDataMerger(Messages, nowMs = { 500L }),
        noChangeMessage = "unchanged", initialUploadMessage = "initial",
        inProgressError = { IllegalStateException("busy") }, nowMs = { 900L }, deferredMessage = "pending",
        requestedTargetId = "target"
    )

    private fun song(id: Long) = SyncSong(id = id, name = "song $id", album = "netease", addedAt = 10)

    private fun playlist(time: Long, vararg songs: SyncSong) =
        SyncPlaylist(id = 7, name = "local", songs = songs.toList(), modifiedAt = time, songOrderVersion = 1)

    private fun assertMemberIds(vararg ids: Long) {
        assertEquals(ids.toList(), local.data.playlists.single().songs.map { it.id })
        assertEquals(ids.toList(), backend.data!!.playlists.single().songs.map { it.id })
    }

    private fun history(id: Long) = SyncRecentPlay(id, SyncSong(id = id, album = "netease"), id * 100L, "remote")

    private class MemoryStore(private val store: SyncPlaybackDatasetStore) : SyncLocalDataStore {
        var initialized = true
        var epoch = 10L
        var data = SyncData(playlists = listOf(SyncPlaylist(id = 7L, name = "local", songOrderVersion = 1)))
        var remoteChanged = false
        var applied = 0
        var acceptApply = true
        var rejectAfterPlaylists = false
        var guardHistory = false
        val remoteChangeFlags = ArrayList<Boolean>()
        var onApply: () -> Unit = {}
        override suspend fun awaitInitialized() = initialized
        override fun mutationVersion() = epoch
        var onSnapshot: () -> Unit = {}
        var playbackCurrent = true
        override suspend fun isPlaybackCurrent(dataset: SyncDataset) = playbackCurrent
        override suspend fun snapshot(): SyncDataset {
            val captured = data
            onSnapshot()
            return store.fromLegacy(captured)
        }
        override suspend fun apply(dataset: SyncDataset, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean =
            applyWithPlaylistCheckpoint(dataset, remoteChanged, expectedMutationVersion) {}

        override suspend fun applyWithPlaylistCheckpoint(
            dataset: SyncDataset,
            remoteChanged: Boolean,
            expectedMutationVersion: Long,
            onPlaylistsApplied: () -> Unit
        ): Boolean {
            val data = dataset.readForTest()
            assertEquals(epoch, expectedMutationVersion)
            applied++
            this.remoteChanged = remoteChanged
            remoteChangeFlags += remoteChanged
            onApply()
            if (acceptApply) {
                this.data = if (guardHistory && !remoteChanged && this.data.recentPlays.isNotEmpty()) {
                    data.copy(recentPlays = this.data.recentPlays)
                } else data
                onPlaylistsApplied()
            }
            return acceptApply && !rejectAfterPlaylists
        }
    }

    private class Conflict : IOException()

    private class MemoryBackend(private val store: SyncPlaybackDatasetStore) : SyncBackend<Int> {
        var data: SyncData? = null
        var version = 1
        var firstSync = true
        var changed = false
        var compareSavedVersion = false
        var migration = false
        var savedVersion: Int? = null
        var savedTime: Long? = null
        var playlistCheckpointData: String? = null
        var completedTime: Long? = null
        var acceptCompletedTime = true
        var followUps = 0
        var lastError: Throwable? = null
        var fetchError: Throwable? = null
        var onFetch: () -> Unit = {}
        var onUpload: () -> Unit = {}
        override val isFirstSync get() = firstSync
        override var lastSyncTime = 0L
        override val mutationConflictMessage = "local edited"
        override suspend fun fetch(): Result<SyncDatasetRemoteSnapshot<Int>> {
            onFetch()
            fetchError?.let { return Result.failure(it) }
            return Result.success(SyncDatasetRemoteSnapshot(data?.let { store.fromLegacy(it) }, version, migration))
        }
        override suspend fun refetch(version: Int) = Result.success(SyncDatasetRemoteSnapshot(data?.let { store.fromLegacy(it) }, this.version))
        override suspend fun upload(data: SyncDataset, version: Int): Result<Int> {
            return try {
                onUpload()
                this.data = data.readForTest()
                this.version++
                Result.success(this.version)
            } catch (error: IOException) {
                Result.failure(error)
            }
        }
        override fun remoteChanged(version: Int) =
            if (compareSavedVersion) savedVersion?.let { it != version } ?: false else changed
        override fun isConflict(error: Throwable?) = error is Conflict
        override fun saveRemoteVersion(version: Int) { savedVersion = version }
        override fun saveSyncTime(timestamp: Long) { savedTime = timestamp }
        override fun playlistCheckpoint() = playlistCheckpointData
        override fun savePlaylistCheckpoint(checkpoint: String) { playlistCheckpointData = checkpoint }
        override fun saveCompletedSyncTime(timestamp: Long): Boolean {
            if (acceptCompletedTime) completedTime = timestamp
            return acceptCompletedTime
        }
        override fun scheduleFollowUp() { followUps++ }
        override fun onFailure(error: Throwable) { lastError = error }
    }

    private object Messages : SyncMergeHost {
        override val favoritesPlaylistId = -1001L
        override val mergeSuccessMessage = "merged"
        override val initialUploadMessage = "initial"
        override fun systemPlaylist(id: Long, name: String): SyncSystemPlaylist? = null
        override fun localRenameMessage(name: String) = name
        override fun remoteRenameMessage(name: String) = name
    }
}
