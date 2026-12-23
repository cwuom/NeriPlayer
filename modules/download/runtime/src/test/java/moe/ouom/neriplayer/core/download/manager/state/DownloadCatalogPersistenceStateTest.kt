package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogDelta
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCatalogPersistenceStateTest {
    private fun song(stableKey: String?, path: String = "/music/$stableKey.flac") = DownloadedSong(
        id = 1L,
        name = "Song",
        artist = "Artist",
        album = "Album",
        filePath = path,
        fileSize = 1L,
        downloadTime = 1L,
        stableKey = stableKey
    )

    private fun delta(
        upserts: List<DownloadedSong> = emptyList(),
        removed: Set<String> = emptySet(),
        full: Boolean = false
    ) = DownloadedSongCatalogDelta(upserts, removed, full)

    @Test
    fun `merged upserts and removals drain as one delta`() {
        val state = DownloadCatalogPersistenceState<String>()
        val first = song("a")

        state.accumulateDelta(delta(removed = setOf("a", "b")), maxEntries = 10)
        state.accumulateDelta(delta(upserts = listOf(first)), maxEntries = 10)
        val drained = state.drainPendingDelta()

        assertFalse(drained.full)
        assertEquals(listOf(first), drained.delta.upserts)
        assertEquals(setOf("b"), drained.delta.removedStableKeys)
        assertTrue(state.drainPendingDelta().delta.isEmpty)
    }

    @Test
    fun `upserts clear removals by trimmed stable key and retain songs with blank keys`() {
        val state = DownloadCatalogPersistenceState<String>()
        val trimmedKey = song(" restored ")
        val blankKey = song(" ", "/music/no-stable-key.flac")
        state.accumulateDelta(delta(removed = setOf("restored", "still-removed")), maxEntries = 10)

        state.accumulateDelta(delta(upserts = listOf(trimmedKey, blankKey)), maxEntries = 10)
        val drained = state.drainPendingDelta()

        assertFalse(drained.full)
        assertEquals(listOf(trimmedKey, blankKey), drained.delta.upserts)
        assertEquals(setOf("still-removed"), drained.delta.removedStableKeys)
    }

    @Test
    fun `removal drops a pending upsert with the same stable key`() {
        val state = DownloadCatalogPersistenceState<String>()

        state.accumulateDelta(delta(upserts = listOf(song("a"), song(null, "/music/x.flac"))), maxEntries = 10)
        state.accumulateDelta(delta(removed = setOf("a")), maxEntries = 10)
        val drained = state.drainPendingDelta()

        assertEquals(listOf("/music/x.flac"), drained.delta.upserts.map { it.filePath })
        assertEquals(setOf("a"), drained.delta.removedStableKeys)
    }

    @Test
    fun `null, full or oversized deltas collapse into a full rewrite`() {
        val state = DownloadCatalogPersistenceState<String>()

        state.accumulateDelta(null, maxEntries = 10)
        assertTrue(state.drainPendingDelta().full)

        state.accumulateDelta(delta(full = true), maxEntries = 10)
        assertTrue(state.drainPendingDelta().full)

        state.accumulateDelta(delta(upserts = listOf(song("a"), song("b"))), maxEntries = 1)
        val oversized = state.drainPendingDelta()
        assertTrue(oversized.full)
        assertTrue(oversized.delta.isEmpty)
    }

    @Test
    fun `deltas are ignored once a full rewrite is pending until discarded`() {
        val state = DownloadCatalogPersistenceState<String>()

        state.accumulateDelta(null, maxEntries = 10)
        state.accumulateDelta(delta(upserts = listOf(song("a"))), maxEntries = 10)
        val drained = state.drainPendingDelta()
        assertTrue(drained.full)
        assertTrue(drained.delta.isEmpty)

        state.accumulateDelta(null, maxEntries = 10)
        state.discardPendingDelta()
        state.accumulateDelta(delta(upserts = listOf(song("a"))), maxEntries = 10)
        assertFalse(state.drainPendingDelta().full)
    }

    @Test
    fun `changes that keep coming cannot put the write off forever`() {
        val state = DownloadCatalogPersistenceState<String>()
        fun delayAt(nowMs: Long) = state.persistDelayMs(nowMs, debounceMs = 1_200L, maxWaitMs = 10_000L)

        assertEquals(1_200L, delayAt(100_000L))
        assertEquals(1_200L, delayAt(105_000L))
        assertEquals(1_000L, delayAt(109_000L))
        assertEquals(0L, delayAt(111_000L))

        state.drainPendingDelta()
        assertEquals("the next change starts over", 1_200L, delayAt(112_000L))
    }

    @Test
    fun `persist job is replaced through cancel, attach and clear`() {
        val state = DownloadCatalogPersistenceState<String>()
        val job = Job()

        assertEquals(1L, state.nextPersistGeneration())
        assertEquals(1L, state.persistGeneration())
        state.attachPersistJob(job)
        assertSame(job, state.persistJob)
        state.cancelPersistJob()
        assertTrue(job.isCancelled)
        state.clearPersistJob()
        assertNull(state.persistJob)
        state.cancelPersistJob()

        state.restorePersistGenerationForTest(9L)
        assertEquals(9L, state.persistGeneration())
    }

    @Test
    fun `backup job keeps its slot until it is cleared`() {
        val state = DownloadCatalogPersistenceState<String>()
        val job = Job()

        assertNull(state.backupJob)
        state.attachBackupJob(job)
        assertSame(job, state.backupJob)
        state.clearBackupJob()
        assertNull(state.backupJob)
        job.cancel()
    }

    @Test
    fun `reconcile requests keep the strongest force flag until taken`() {
        val state = DownloadCatalogPersistenceState<String>()
        val job = Job()

        state.requestReconcile(forceRefresh = true)
        state.requestReconcile(forceRefresh = false)
        state.attachReconcileJob(job)
        assertSame(job, state.reconcileJob)
        assertTrue(state.takeReconcileForceRefresh())
        assertFalse(state.takeReconcileForceRefresh())
        state.clearReconcileJob()
        assertNull(state.reconcileJob)
        job.cancel()
    }

    @Test
    fun `fast index queue keeps the latest request and releases its job when drained`() {
        val state = DownloadCatalogPersistenceState<String>()
        val job = Job()

        state.offerFastIndexRequest("old")
        state.offerFastIndexRequest("new")
        state.attachFastIndexJob(job)
        assertEquals("new", state.pendingFastIndexRequest)
        assertEquals("new", state.takeFastIndexRequest())
        assertSame(job, state.fastIndexJob)

        assertNull(state.takeFastIndexRequest())
        assertNull(state.fastIndexJob)
        job.cancel()
    }

    @Test
    fun `test fixture restores the previous jobs and queued work`() {
        val state = DownloadCatalogPersistenceState<String>()
        val persist = Job()
        val reconcile = Job()
        val fastIndex = Job()
        try {
            state.attachPersistJob(persist)
            state.attachReconcileJob(reconcile)
            state.attachFastIndexJob(fastIndex)
            state.requestReconcile(forceRefresh = true)
            state.offerFastIndexRequest("previous")
            val restore = state.captureScheduledWorkForTest()

            assertTrue(state.takeReconcileForceRefresh())
            state.clearPersistJob()
            state.clearReconcileJob()
            state.releaseFastIndexJob(fastIndex)
            state.offerFastIndexRequest("fixture")
            restore()

            assertSame(persist, state.persistJob)
            assertSame(reconcile, state.reconcileJob)
            assertSame(fastIndex, state.fastIndexJob)
            assertTrue(state.takeReconcileForceRefresh())
            assertEquals("previous", state.pendingFastIndexRequest)
        } finally {
            persist.cancel()
            reconcile.cancel()
            fastIndex.cancel()
        }
    }

    @Test
    fun `fast index job is only released by its owner`() {
        val state = DownloadCatalogPersistenceState<String>()
        val current = Job()
        val stale = Job()

        state.attachFastIndexJob(current)
        state.releaseFastIndexJob(stale)
        assertSame(current, state.fastIndexJob)
        state.releaseFastIndexJob(current)
        assertNull(state.fastIndexJob)
        current.cancel()
        stale.cancel()
    }
}
