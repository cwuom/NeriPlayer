package moe.ouom.neriplayer.core.download.execution.persistence

import android.os.Environment
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.core.download.execution.persistence.CancellationBoundary
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowStatFs

@RunWith(AndroidJUnit4::class)
class DownloadExecutionRoomOperationTransitionTest {
    private val payloadReads = AtomicInteger()
    private val fixture = DownloadExecutionRoomFixture(payloadReads)
    private val context get() = fixture.context
    private val database get() = fixture.database
    private val store = DownloadExecutionRoomStore

    @After
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `a late automatic host write preserves the user takeover of a running download`() = runTest {
        for (wifiOnly in listOf(true, false)) {
            val song = testSong(if (wifiOnly) 11L else 12L)
            val original = request(song, attemptId = 7L, userInitiated = false).copy(wifiOnly = wifiOnly)
            fixture.upsert(original, "RUNNING")
            val stale = requireNotNull(fixture.read(original.operationId))
            assertEquals(wifiOnly, stale.wifiOnly)
            val promoted = requireNotNull(
                store.promoteUserInitiatedOperation(context, stale.operationId, song.stableKey(), database)
            )
            assertTrue(promoted.userInitiated)
            assertFalse(promoted.wifiOnly)

            fixture.upsert(stale, "RUNNING")

            val current = requireNotNull(fixture.read(stale.operationId))
            assertEquals(stale.operationId, current.operationId)
            assertEquals(stale.attemptId, current.attemptId)
            assertEquals("RUNNING", fixture.state(current.operationId))
            assertTrue(current.userInitiated)
            assertFalse(current.wifiOnly)
        }
    }

    @Test
    fun `server retry after deadline persists and blocks recovery until due without bypassing attempt guards`() = runTest {
        val song = testSong(17L)
        fixture.upsert(request(song, operationId = "server-retry", attemptId = 4L), "RUNNING")
        val now = 1_000L
        val notBefore = now + checkNotNull(SubsonicException.http(429, "120").retryAfterMs)
        assertFalse(store.updateState(context, "server-retry", "RETRYABLE", "DOWNLOAD_SERVER_RETRY_AFTER",
            database, nowMs = now, expectedAttemptId = 5L, retryNotBeforeMs = notBefore))
        assertEquals("RUNNING", fixture.row("server-retry").state)
        assertTrue(store.updateState(context, "server-retry", "RETRYABLE", "DOWNLOAD_SERVER_RETRY_AFTER",
            database, nowMs = now, expectedAttemptId = 4L, retryNotBeforeMs = notBefore))

        assertEquals(notBefore, fixture.row("server-retry").nextRetryAtMs)
        assertEquals(0, fixture.operationDao.clearRetryDeadlinesForImmediateRecovery(now + 1L))
        assertEquals(notBefore, fixture.row("server-retry").nextRetryAtMs)
        val waiting = DownloadExecutionRoomStore.listSchedulableForPumpPage(context, null,
            limit = 10, database = database, nowMs = notBefore - 1L)
        assertTrue(waiting.requests.isEmpty())
        assertEquals(notBefore, waiting.nextRetryAtMs)
        val resumed = DownloadExecutionRoomStore.listSchedulableForPumpPage(context, null,
            limit = 10, database = database, nowMs = notBefore)
        assertEquals(listOf("server-retry"), resumed.requests.map { it.operationId })
    }

    @Test
    fun `server retry after survives process restart while ordinary retries rearm and explicit resume clears it`() = runTest {
        val server = testSong(17L)
        val ordinary = testSong(18L)
        val orphan = testSong(19L)
        val now = 1_000L
        val deadline = 121_000L
        fixture.upsert(request(server, operationId = "server-restart"), "RUNNING")
        assertTrue(store.updateState(context, "server-restart", "RETRYABLE", "DOWNLOAD_SERVER_RETRY_AFTER",
            database, nowMs = now, retryNotBeforeMs = deadline))
        fixture.rewrite("server-restart") { it.copy(hostProcessToken = "previous-process", hostAdmittedAtMs = now) }
        fixture.upsert(request(ordinary, operationId = "ordinary-restart"), "RETRYABLE")
        fixture.rewrite("ordinary-restart") { it.copy(nextRetryAtMs = Long.MAX_VALUE, lastErrorCode = null,
            hostProcessToken = "previous-process", hostAdmittedAtMs = now) }
        fixture.upsert(request(orphan, operationId = "orphan-restart"), "RUNNING")
        fixture.rewrite("orphan-restart") { it.copy(hostProcessToken = "previous-process", hostAdmittedAtMs = now) }

        assertEquals(setOf(orphan.stableKey()), store.requeueOrphanedRunningOperations(context, database))
        assertEquals(deadline, fixture.row("server-restart").nextRetryAtMs)
        assertEquals(setOf(server.stableKey(), ordinary.stableKey(), orphan.stableKey()),
            store.rearmRetryableOperationsAfterProcessRestart(context, database))
        val serverRow = fixture.row("server-restart")
        assertEquals("RETRYABLE", serverRow.state)
        assertEquals(deadline, serverRow.nextRetryAtMs)
        assertNull(serverRow.hostProcessToken)
        assertNull(serverRow.hostAdmittedAtMs)
        assertEquals("QUEUED", fixture.row("ordinary-restart").state)
        assertNull(fixture.row("ordinary-restart").nextRetryAtMs)
        assertEquals("QUEUED", fixture.row("orphan-restart").state)
        val waiting = DownloadExecutionRoomStore.listSchedulableForPumpPage(context, null,
            limit = 10, database = database, nowMs = deadline - 1L)
        assertFalse(waiting.requests.any { it.operationId == "server-restart" })
        val due = DownloadExecutionRoomStore.listSchedulableForPumpPage(context, null,
            limit = 10, database = database, nowMs = deadline)
        assertTrue(due.requests.any { it.operationId == "server-restart" })

        assertTrue(store.prepareExplicitResume(context, "server-restart", server.stableKey(), database))
        assertEquals("RETRYABLE", fixture.row("server-restart").state)
        assertNull(fixture.row("server-restart").nextRetryAtMs)
    }

    @Test
    fun `already downloaded completion closes queued work and its batch member`() = runTest {
        val song = testSong(1L)
        val identity = fixture.createBatch(listOf(song))
        val (request) = fixture.enqueueBatchMembers(identity, listOf(song), attemptId = 2L)
        fixture.rewrite(request.operationId) { it.copy(hostProcessToken = "host", hostAdmittedAtMs = 1L) }

        assertFalse(markAlreadyDownloaded(" ", song.stableKey()))
        assertFalse(markAlreadyDownloaded(request.operationId, " "))
        assertFalse(markAlreadyDownloaded("missing", song.stableKey()))
        assertFalse(markAlreadyDownloaded(request.operationId, testSong(2L).stableKey()))
        assertFalse(markAlreadyDownloaded(request.operationId, song.stableKey(), expectedAttemptId = 3L))

        assertTrue(markAlreadyDownloaded(request.operationId, song.stableKey(), expectedAttemptId = 2L))

        val row = fixture.row(request.operationId)
        assertEquals("COMPLETED", row.state)
        assertEquals("DOWNLOAD_ALREADY_PRESENT", row.lastErrorCode)
        assertNull(row.hostProcessToken)
        assertEquals(DownloadBatchMemberTerminal.COMPLETED, fixture.member(identity, song).terminalBits)
        assertEquals(DownloadBatchState.COMPLETED, fixture.batchStateBits(identity))

        assertTrue(markAlreadyDownloaded(request.operationId, song.stableKey()))
        assertFalse(markAlreadyDownloaded(request.operationId, song.stableKey(), expectedAttemptId = 7L))
    }

    @Test
    fun `already downloaded completion refuses stopped committed and malformed operations`() = runTest {
        fixture.upsert(request(testSong(1L)), "QUEUED")
        fixture.upsert(request(testSong(2L)), "COMMITTING")
        fixture.upsert(request(testSong(3L)), "RUNNING")
        fixture.rewrite("op-1") { it.copy(stopRequestedByUser = true) }
        fixture.rewrite("op-3") { it.copy(sourceHintJson = "not-json") }

        assertFalse(markAlreadyDownloaded("op-1", testSong(1L).stableKey()))
        assertFalse(markAlreadyDownloaded("op-2", testSong(2L).stableKey()))
        assertEquals("COMMITTING", fixture.state("op-2"))
        assertFalse(markAlreadyDownloaded("op-3", testSong(3L).stableKey()))
        assertEquals("INVALID", fixture.state("op-3"))
    }

    @Test
    fun `core publication recovery reopens only finished operations`() = runTest {
        val song = testSong(1L)
        fixture.upsert(request(song), "COMPLETED")
        fixture.upsert(request(testSong(2L)), "QUEUED")

        assertFalse(store.reopenCorePublicationRecovery(context, "op-1", " ", "PENDING", database))
        assertFalse(store.reopenCorePublicationRecovery(context, " ", song.stableKey(), "PENDING", database))
        assertFalse(store.reopenCorePublicationRecovery(context, "missing", song.stableKey(), "PENDING", database))
        assertFalse(store.reopenCorePublicationRecovery(context, "op-2", testSong(2L).stableKey(), "PENDING", database))
        assertTrue(store.reopenCorePublicationRecovery(context, "op-1", song.stableKey(), "PENDING", database))

        assertEquals("DEGRADED_COMPLETE", fixture.state("op-1"))
        assertEquals("PENDING", fixture.row("op-1").lastErrorCode)
    }

    @Test
    fun `publication recovery respects user stops on completed and finalized downloads`() = runTest {
        listOf("COMPLETED", "FINALIZED").forEachIndexed { index, state ->
            val song = testSong(index + 1L)
            val id = "stopped-$state"
            fixture.upsert(request(song, operationId = id), state)
            fixture.rewrite(id) { it.copy(stopRequestedByUser = true, lastErrorCode = "USER_CANCELLED") }

            assertFalse(store.reopenCorePublicationRecovery(context, id, song.stableKey(), "PENDING", database))
            val row = fixture.row(id)
            assertEquals(state, row.state)
            assertTrue(row.stopRequestedByUser)
            assertEquals("USER_CANCELLED", row.lastErrorCode)
        }

        val queued = testSong(4L)
        fixture.upsert(request(queued), "QUEUED")
        assertFalse(store.reopenCorePublicationRecovery(context, "op-4", queued.stableKey(), "PENDING", database))
        assertEquals("QUEUED", fixture.state("op-4"))

        val song = testSong(3L)
        fixture.upsert(request(song), "FINALIZED")
        assertTrue(store.reopenCorePublicationRecovery(context, "op-3", song.stableKey(), "PENDING", database))
        assertEquals("DEGRADED_COMPLETE", fixture.state("op-3"))
        assertEquals("PENDING", fixture.row("op-3").lastErrorCode)
    }

    @Test
    fun `missing post core artifacts reopen a fresh transfer for the same attempt`() = runTest {
        val song = testSong(1L)
        fixture.upsert(request(song, attemptId = 4L), "CORE_COMMITTED")
        fixture.upsert(request(testSong(2L)), "QUEUED")

        assertFalse(reopenMissing(" ", song.stableKey(), 4L))
        assertFalse(reopenMissing("op-1", "", 4L))
        assertFalse(reopenMissing("missing", song.stableKey(), 4L))
        assertFalse(reopenMissing("op-2", testSong(2L).stableKey(), null))
        assertFalse(reopenMissing("op-1", song.stableKey(), 5L))
        assertTrue(reopenMissing("op-1", song.stableKey(), 4L))

        assertEquals("RUNNING", fixture.state("op-1"))
    }

    @Test
    fun `claiming a due retry clears its deadline and keeps the count for the next backoff`() = runTest {
        val song = testSong(1L)
        val id = "op-1"
        fixture.upsert(request(song), "QUEUED", createdAtMs = 100L)
        assertTrue(store.markScheduleRejectedRetryable(context, id, song.stableKey(), "HOST_FULL", database, nowMs = 1_000L))
        val waiting = fixture.row(id)
        assertEquals(1, waiting.retryCount)
        val due = checkNotNull(waiting.nextRetryAtMs)
        assertTrue(due > 1_000L)
        assertFalse(store.tryStart(context, id, database = database, nowMs = due - 1))
        assertTrue(store.tryStart(context, id, database = database, nowMs = due))
        val running = fixture.row(id)
        assertEquals("RUNNING", running.state)
        assertNull(running.nextRetryAtMs)
        assertEquals(1, running.retryCount)

        val now = running.updatedAtMs + 1
        assertEquals(0, fixture.operationDao.transitionToRetryable(
            operationId = id, expectedStates = listOf("RUNNING"), expectedRetryCount = 1,
            expectedUpdatedAtMs = waiting.updatedAtMs, retryCount = 2, nextRetryAtMs = now,
            updatedAtMs = now, errorCode = "HOST_FULL"
        ))
        assertEquals(running, fixture.row(id))
        assertTrue(store.updateState(context, id, "RETRYABLE", "HOST_FULL", database, nowMs = now))
        val retried = fixture.row(id)
        assertEquals(2, retried.retryCount)
        assertEquals(now + 2 * (due - 1_000L), retried.nextRetryAtMs)
    }

    @Test
    fun `schedule rejection backs off reusable work once`() = runTest {
        val song = testSong(1L)
        fixture.upsert(request(song), "QUEUED")
        fixture.upsert(request(testSong(2L)), "COMPLETED")

        assertFalse(store.markScheduleRejectedRetryable(context, "op-1", " ", "HOST_FULL", database))
        assertFalse(store.markScheduleRejectedRetryable(context, "missing", song.stableKey(), "HOST_FULL", database))
        assertFalse(store.markScheduleRejectedRetryable(context, "op-2", testSong(2L).stableKey(), "HOST_FULL", database))
        assertTrue(store.markScheduleRejectedRetryable(context, "op-1", song.stableKey(), "HOST_FULL", database, nowMs = 1_000L))

        val retryable = fixture.row("op-1")
        assertEquals("RETRYABLE", retryable.state)
        assertEquals("HOST_FULL", retryable.lastErrorCode)
        assertEquals(1, retryable.retryCount)
        assertTrue((retryable.nextRetryAtMs ?: 0L) > 1_000L)

        assertTrue(store.markScheduleRejectedRetryable(context, "op-1", song.stableKey(), "HOST_FULL", database))
        assertEquals(1, fixture.row("op-1").retryCount)
    }

    @Test
    fun `waiting storage mutations are promoted back into the queue`() = runTest {
        val song = testSong(1L)
        val malformed = testSong(2L)
        fixture.upsert(request(song), WAITING_STORAGE_MUTATION_OPERATION_STATE)
        fixture.upsert(request(malformed), WAITING_STORAGE_MUTATION_OPERATION_STATE)
        fixture.upsert(request(testSong(3L)), "QUEUED")
        fixture.rewrite("op-2") { it.copy(sourceHintJson = "not-json") }

        assertFalse(store.promoteWaitingStorageMutation(context, "op-1", " ", database))
        assertFalse(store.promoteWaitingStorageMutation(context, "missing", song.stableKey(), database))
        assertFalse(store.promoteWaitingStorageMutation(context, "op-3", testSong(3L).stableKey(), database))
        assertFalse(store.promoteWaitingStorageMutation(context, "op-2", malformed.stableKey(), database))
        assertEquals("INVALID", fixture.state("op-2"))

        assertTrue(store.promoteWaitingStorageMutation(context, "op-1", song.stableKey(), database))
        assertEquals("QUEUED", fixture.state("op-1"))
    }

    @Test
    fun `staging preparation persists the preserve flag once`() = runTest {
        val song = testSong(1L)
        fixture.upsert(request(song), "RUNNING")

        assertFalse(store.markStagingPrepared(context, "op-1", " ", database))
        assertFalse(store.markStagingPrepared(context, "missing", song.stableKey(), database))
        assertFalse(store.markStagingPrepared(context, "op-1", testSong(2L).stableKey(), database))
        assertFalse(fixture.read("op-1")!!.preserveStaging)

        assertTrue(store.markStagingPrepared(context, "op-1", song.stableKey(), database))
        assertTrue(fixture.read("op-1")!!.preserveStaging)
        val updatedAt = fixture.row("op-1").updatedAtMs
        assertTrue(store.markStagingPrepared(context, "op-1", song.stableKey(), database))
        assertEquals(updatedAt, fixture.row("op-1").updatedAtMs)
    }

    @Test
    fun `user initiated promotion upgrades automatic requests without resetting them`() = runTest {
        val automatic = testSong(1L)
        val manual = testSong(2L)
        val malformed = testSong(3L)
        fixture.upsert(request(automatic, userInitiated = false), "RETRYABLE")
        fixture.upsert(request(manual), "RUNNING")
        fixture.upsert(request(malformed, userInitiated = false), "QUEUED")
        fixture.upsert(request(testSong(4L)), "COMPLETED")
        fixture.rewrite("op-3") { it.copy(sourceHintJson = "not-json") }

        assertNull(store.promoteUserInitiatedOperation(context, " ", automatic.stableKey(), database))
        assertNull(store.promoteUserInitiatedOperation(context, "op-1", " ", database))
        assertNull(store.promoteUserInitiatedOperation(context, "missing", automatic.stableKey(), database))
        assertNull(store.promoteUserInitiatedOperation(context, "op-4", testSong(4L).stableKey(), database))
        assertNull(store.promoteUserInitiatedOperation(context, "op-3", malformed.stableKey(), database))
        assertEquals("INVALID", fixture.state("op-3"))

        val promoted = store.promoteUserInitiatedOperation(context, "op-1", automatic.stableKey(), database)
        assertTrue(promoted!!.userInitiated)
        assertTrue(fixture.read("op-1")!!.userInitiated)
        assertEquals("RETRYABLE", fixture.state("op-1"))
        assertEquals("op-2", store.promoteUserInitiatedOperation(context, "op-2", manual.stableKey(), database)?.operationId)
    }

    @Test
    fun `taking over an automatic download uses the confirmed network and leaves its recovery batch`() = runTest {
        val onMobile = testSong(1L)
        val onWifi = testSong(2L)
        val batch = fixture.createBatch(listOf(onMobile, onWifi), networkGeneration = 0L)
        listOf(onMobile, onWifi).forEach { song ->
            fixture.upsert(
                request(song, userInitiated = false, requiresWifiNetwork = true).copy(
                    wifiOnly = true, batchId = batch.batchId, batchGeneration = batch.generation
                ),
                "RETRYABLE"
            )
        }

        store.promoteUserInitiatedOperation(context, "op-1", onMobile.stableKey(), database, requiresWifiNetwork = false)
        store.promoteUserInitiatedOperation(context, "op-2", onWifi.stableKey(), database, requiresWifiNetwork = true)

        listOf("op-1" to false, "op-2" to true).forEach { (operationId, requiresWifiNetwork) ->
            val taken = fixture.read(operationId)!!
            assertTrue(taken.userInitiated)
            assertFalse(taken.wifiOnly)
            assertEquals(requiresWifiNetwork, taken.requiresWifiNetwork)
            assertEquals(requiresWifiNetwork, store.readCachedNetworkPolicyForTesting(operationId))
            assertNull(taken.batchId)
            assertNull(fixture.operationDao.findHeader(operationId)?.batchId)
        }
    }

    @Test
    fun `attempt ids are written once for legacy rows`() = runTest {
        val legacy = testSong(1L)
        val attempted = testSong(2L)
        fixture.upsert(request(legacy), "QUEUED")
        fixture.upsert(request(attempted, attemptId = 8L), "QUEUED")

        assertFalse(store.ensureAttemptId(context, "op-1", " ", 3L, database))
        assertFalse(store.ensureAttemptId(context, " ", legacy.stableKey(), 3L, database))
        assertFalse(store.ensureAttemptId(context, "op-1", legacy.stableKey(), 0L, database))
        assertFalse(store.ensureAttemptId(context, "missing", legacy.stableKey(), 3L, database))
        assertFalse(store.ensureAttemptId(context, "op-1", attempted.stableKey(), 3L, database))

        assertTrue(store.ensureAttemptId(context, "op-1", legacy.stableKey(), 3L, database))
        assertEquals(3L, fixture.read("op-1")!!.attemptId)
        assertTrue(store.ensureAttemptId(context, "op-2", attempted.stableKey(), 8L, database))
        assertFalse(store.ensureAttemptId(context, "op-2", attempted.stableKey(), 9L, database))
        assertEquals(8L, fixture.read("op-2")!!.attemptId)
    }

    @Test
    fun `core commit leaves the batch open without reading the damaged request`() = runTest {
        val song = testSong(1L)
        val batch = fixture.createBatch(listOf(song))
        val id = fixture.enqueueBatchMembers(batch, listOf(song), state = "COMMITTING").single().operationId
        assertEquals(id, fixture.member(batch, song).operationId)
        fixture.rewrite(id) { it.copy(sourceHintJson = "not-json") }
        payloadReads.set(0)

        assertTrue(store.markCoreCommitted(context, id, database))

        assertEquals(0, payloadReads.get())
        assertEquals("CORE_COMMITTED", fixture.state(id))
        assertEquals(DownloadBatchMemberTerminal.NONE, fixture.member(batch, song).terminalBits)
        assertEquals(DownloadBatchState.OPEN, fixture.batchStateBits(batch))
    }

    @Test
    fun `startup binds missing attempts with one header query per 64 rows and stops on clear`() = runTest {
        val pages = AtomicInteger()
        val updatesPerTransaction = ConcurrentLinkedQueue<Int>()
        val transactionDepth = ThreadLocal<Int>()
        val updates = ThreadLocal<Int>()
        val counted = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, _ ->
                // Room 也会上报每条 UPDATE 的嵌套事务，同步回调按线程归到最外层事务
                val depth = transactionDepth.get() ?: 0
                when {
                    sql.startsWith("BEGIN ") -> transactionDepth.set(depth + 1)
                    sql == "END TRANSACTION" && depth > 1 -> transactionDepth.set(depth - 1)
                    sql == "END TRANSACTION" -> {
                        updates.get()?.let { updatesPerTransaction.add(it) }
                        updates.remove()
                        transactionDepth.remove()
                    }
                    sql.startsWith("UPDATE download_operation SET source_hint_json") -> {
                        if (depth == 0) updatesPerTransaction.add(1)
                        else updates.set((updates.get() ?: 0) + 1)
                    }
                    sql.startsWith("SELECT") && "FROM download_operation WHERE operation_id IN" in sql ->
                        pages.incrementAndGet()
                }
            }, Runnable::run)
            .build()
        try {
            val songs = (1L..129L).map { testSong(it) }
            songs.forEach { song ->
                store.upsert(context, request(song), "QUEUED", queueOrder = song.id.toInt(), database = counted)
            }
            val entries = store.listProgressEntriesAnyLibrary(context, counted)
            val attempts = songs.associate { it.stableKey() to it.id }
            assertEquals(129, entries.size)
            pages.set(0)
            updatesPerTransaction.clear()
            store.ensureAttemptIds(context, entries, attempts, counted) { pages.get() == 0 }
            assertEquals(1, pages.get())
            assertEquals(listOf(64), updatesPerTransaction.toList())
            assertEquals(64L, store.read(context, "op-64", counted)?.attemptId)
            assertNull(store.read(context, "op-65", counted)?.attemptId)

            pages.set(0)
            updatesPerTransaction.clear()
            store.ensureAttemptIds(context, entries, attempts, counted) { true }
            assertEquals(3, pages.get())
            assertEquals(listOf(64, 1), updatesPerTransaction.toList())
            assertEquals(129L, store.read(context, "op-129", counted)?.attemptId)
        } finally {
            counted.close()
        }
    }

    @Test
    fun `startup skips replaced batches malformed payloads and attempts already bound by the pump`() = runTest {
        val songs = (1L..5L).map { testSong(it) }
        val batch = fixture.createBatch(songs)
        fixture.enqueueBatchMembers(batch, songs)
        val entries = store.listProgressEntriesAnyLibrary(context, database)
        assertEquals(5, entries.size)
        assertTrue(store.ensureAttemptId(context, "op-1", songs.first().stableKey(), 99L, database))
        fixture.rewrite("op-2") { it.copy(sourceHintJson = "broken") }
        fixture.rewrite("op-3") { it.copy(batchGeneration = batch.generation + 1L) }
        fixture.rewrite("op-4") { it.copy(state = "CANCELLED") }

        store.ensureAttemptIds(context, entries, songs.associate { it.stableKey() to it.id }, database) { true }

        assertEquals(99L, fixture.read("op-1")?.attemptId)
        assertEquals("broken", fixture.row("op-2").sourceHintJson)
        assertNull(fixture.read("op-3")?.attemptId)
        assertNull(fixture.read("op-4")?.attemptId)
        assertEquals(5L, fixture.read("op-5")?.attemptId)
    }

    @Test
    fun `one record that cannot be written does not keep the rest of its page without attempts`() = runTest {
        val songs = (1L..3L).map { testSong(it) }
        songs.forEach { fixture.upsert(request(it), "QUEUED") }
        val entries = store.listProgressEntriesAnyLibrary(context, database)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_second BEFORE UPDATE ON download_operation WHEN OLD.operation_id = 'op-2' " +
                "BEGIN SELECT RAISE(ABORT, 'disk'); END"
        )

        store.ensureAttemptIds(context, entries, songs.associate { it.stableKey() to it.id }, database) { true }

        assertEquals(listOf(1L, null, 3L), songs.map { fixture.read("op-${it.id}")?.attemptId })
    }

    @Test
    fun `clearing stops the retry of single records`() = runTest {
        val songs = (1L..3L).map { testSong(it) }
        songs.forEach { fixture.upsert(request(it), "QUEUED") }
        val entries = store.listProgressEntriesAnyLibrary(context, database)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_all BEFORE UPDATE ON download_operation BEGIN SELECT RAISE(ABORT, 'disk'); END"
        )
        var checks = 0

        store.ensureAttemptIds(context, entries, songs.associate { it.stableKey() to it.id }, database) { ++checks < 3 }

        assertEquals("the page, the first record, then clearing", 3, checks)
    }

    @Test
    fun `core commit marking is idempotent once committed`() = runTest {
        fixture.upsert(request(testSong(1L)), "COMMITTING")
        fixture.upsert(request(testSong(2L)), "QUEUED")

        assertFalse(store.markCoreCommitted(context, " ", database))
        assertFalse(store.markCoreCommitted(context, "missing", database))
        assertFalse(store.markCoreCommitted(context, "op-2", database))
        assertTrue(store.markCoreCommitted(context, "op-1", database))
        assertEquals("CORE_COMMITTED", fixture.state("op-1"))
        assertTrue(store.markCoreCommitted(context, "op-1", database))
    }

    @Test
    fun `explicit cancellation picks the transfer stopped or commit boundary path`() = runTest {
        fixture.upsert(request(testSong(1L)), "QUEUED")
        fixture.upsert(request(testSong(2L)), "STOPPED")
        fixture.upsert(request(testSong(3L)), "CORE_COMMITTED")
        fixture.upsert(request(testSong(4L)), "COMPLETED")
        fixture.rewrite("op-2") { it.copy(stopRequestedByUser = true) }

        assertTrue(store.requestCancel(context, "op-1", database, 10L))
        assertEquals("CANCEL_REQUESTED", fixture.state("op-1"))
        assertTrue(store.requestCancel(context, "op-2", database, 10L))
        assertEquals("CANCEL_REQUESTED", fixture.state("op-2"))
        assertTrue(store.requestCancel(context, "op-3", database, 10L))
        assertEquals("CORE_COMMITTED", fixture.state("op-3"))
        assertTrue(fixture.row("op-3").stopRequestedByUser)
        assertFalse(store.requestCancel(context, "op-4", database, 10L))
    }

    @Test
    fun `stable key cancellation boundaries cancel only rows created before the cutoff`() = runTest {
        val song = testSong(1L)
        val other = testSong(2L)
        fixture.upsert(request(song, operationId = "op-old"), "RUNNING", createdAtMs = 100L)
        fixture.upsert(request(song, operationId = "op-commit"), "ASSETS_ENRICHING", createdAtMs = 150L)
        fixture.upsert(request(song, operationId = "op-excluded"), "QUEUED", createdAtMs = 120L)
        fixture.upsert(request(song, operationId = "op-new"), "QUEUED", createdAtMs = 900L)
        fixture.upsert(request(other, operationId = "op-other"), "QUEUED", createdAtMs = 100L)

        assertEquals(
            emptySet<String>(),
            store.requestCancelForStableKeysBefore(context, listOf(CancellationBoundary(" ", 500L)), database = database)
        )
        val cancelled = store.requestCancelForStableKeysBefore(
            context = context,
            boundaries = listOf(CancellationBoundary(song.stableKey(), 200L), CancellationBoundary(song.stableKey(), 500L)),
            excludedOperationIds = listOf(" op-excluded "),
            database = database
        )

        assertEquals(setOf("op-old", "op-commit"), cancelled)
        assertEquals("CANCEL_REQUESTED", fixture.state("op-old"))
        assertTrue(fixture.row("op-commit").stopRequestedByUser)
        assertEquals("QUEUED", fixture.state("op-excluded"))
        assertEquals("QUEUED", fixture.state("op-new"))
        assertEquals("QUEUED", fixture.state("op-other"))
    }

    @Test
    fun `an automatic song that was already picked does not start once the phone is short of space`() = runTest {
        fixture.upsert(request(testSong(1L), userInitiated = false).copy(wifiOnly = true), "QUEUED", queueOrder = 1)
        fixture.upsert(request(testSong(2L)), "QUEUED", queueOrder = 2)
        fixture.upsert(request(testSong(3L), userInitiated = false).copy(wifiOnly = true), "RUNNING", queueOrder = 3)

        reportFreeSpace(gigabytes = 31)
        assertFalse(store.tryAcquireHostAdmission(context, "op-1", capacity = 3, nowMs = 1_000L, database = database))
        assertEquals("it stays in the queue", "QUEUED", fixture.state("op-1"))
        assertTrue("the user's own download goes past it", store.tryAcquireHostAdmission(context, "op-2", capacity = 3, nowMs = 1_000L, database = database))
        assertTrue("one that is being written goes on", store.tryAcquireHostAdmission(context, "op-3", capacity = 3, nowMs = 1_000L, database = database))

        reportFreeSpace(gigabytes = 32)
        assertTrue(store.tryAcquireHostAdmission(context, "op-1", capacity = 3, nowMs = 1_000L, database = database))
    }

    private fun reportFreeSpace(gigabytes: Int) {
        val blocks = gigabytes * ((1 shl 30) / ShadowStatFs.BLOCK_SIZE)
        ShadowStatFs.registerStats(Environment.getDataDirectory().path, 2 * blocks, blocks, blocks)
    }

    @Test
    fun `host admission hands out bounded slots to the head of the pump queue`() = runTest {
        fixture.upsert(request(testSong(1L)), "QUEUED", queueOrder = 1)
        fixture.upsert(request(testSong(2L)), "QUEUED", queueOrder = 2)
        fixture.upsert(request(testSong(3L)), "RUNNING", queueOrder = 3)
        fixture.upsert(request(testSong(4L)), "RUNNING", queueOrder = 4)
        fixture.upsert(request(testSong(5L)), "COMPLETED", queueOrder = 5)
        fixture.rewrite("op-4") { it.copy(stopRequestedByUser = true) }

        assertFalse(store.tryAcquireHostAdmission(context, "op-1", capacity = 0, nowMs = 1_000L, database = database))
        assertFalse(store.tryAcquireHostAdmission(context, " ", capacity = 2, nowMs = 1_000L, database = database))
        assertFalse(store.tryAcquireHostAdmission(context, "missing", capacity = 2, nowMs = 1_000L, database = database))
        assertFalse(store.tryAcquireHostAdmission(context, "op-2", capacity = 2, nowMs = 1_000L, database = database))
        assertFalse(store.tryAcquireHostAdmission(context, "op-4", capacity = 2, nowMs = 1_000L, database = database))
        assertFalse(store.tryAcquireHostAdmission(context, "op-5", capacity = 2, nowMs = 1_000L, database = database))

        assertTrue(store.tryAcquireHostAdmission(context, "op-1", capacity = 2, nowMs = 1_000L, database = database))
        assertTrue(store.tryAcquireHostAdmission(context, "op-1", capacity = 2, nowMs = 1_000L, database = database))
        assertTrue(store.tryAcquireHostAdmission(context, "op-3", capacity = 2, nowMs = 1_000L, database = database))
        assertEquals(2, store.currentHostAdmissionCount(context, nowMs = 1_000L, database = database))
        assertFalse(store.tryAcquireHostAdmission(context, "op-2", capacity = 2, nowMs = 1_000L, database = database))

        store.releaseHostAdmissions(context, listOf(" ", ""), database)
        assertEquals(2, store.currentHostAdmissionCount(context, nowMs = 1_000L, database = database))
        store.releaseHostAdmissions(context, listOf("op-1", "op-3", "op-1"), database)
        assertEquals(0, store.currentHostAdmissionCount(context, nowMs = 1_000L, database = database))
        assertNull(fixture.row("op-1").hostProcessToken)
    }

    @Test
    fun `retry backoff keeps pump admission closed until the deadline`() = runTest {
        fixture.upsert(request(testSong(1L)), "RETRYABLE")
        fixture.rewrite("op-1") { it.copy(nextRetryAtMs = 5_000L) }

        assertFalse(store.tryAcquireHostAdmission(context, "op-1", capacity = 1, nowMs = 1_000L, database = database))
        assertTrue(store.tryAcquireHostAdmission(context, "op-1", capacity = 1, nowMs = 6_000L, database = database))
        assertNotNull(fixture.row("op-1").hostProcessToken)
    }

    @Test
    fun `fully cleared operations are purged unless they retain a recovery stop`() = runTest {
        fixture.upsert(request(testSong(1L)), "CANCELLED")
        fixture.upsert(request(testSong(2L)), "CORE_COMMITTED")
        fixture.upsert(request(testSong(3L)), "QUEUED")

        assertEquals(0, store.purgeFullyClearedOperations(context, listOf(" "), database))
        assertEquals(1, store.purgeFullyClearedOperations(context, listOf("op-1", "op-2"), database))

        assertNull(fixture.state("op-1"))
        val retained = fixture.row("op-2")
        assertTrue(retained.stopRequestedByUser)
        assertEquals("USER_CANCELLED", retained.lastErrorCode)
        assertEquals("QUEUED", fixture.state("op-3"))
    }

    private suspend fun markAlreadyDownloaded(
        operationId: String,
        stableKey: String,
        expectedAttemptId: Long? = null
    ): Boolean {
        return store.markAlreadyDownloadedCompleted(
            context = context,
            operationId = operationId,
            stableKey = stableKey,
            expectedAttemptId = expectedAttemptId,
            database = database
        )
    }

    private suspend fun reopenMissing(operationId: String, stableKey: String, attemptId: Long?): Boolean {
        return store.reopenMissingPostCoreArtifactForFreshTransfer(
            context = context,
            operationId = operationId,
            stableKey = stableKey,
            expectedAttemptId = attemptId,
            errorCode = "MISSING_CORE_AUDIO",
            database = database
        )
    }
}
