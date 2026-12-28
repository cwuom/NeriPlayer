package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.download.presentation.aggregateBatchDownloadProgress
import moe.ouom.neriplayer.core.player.download.source.RetryableDownloadFailureException
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 批次成员漏掉终态回调后，进度卡不能永远停在未完成 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BatchMemberStallSettlementTest {
    private val fixture = DownloadExecutionRoomFixture()
    private val manager = GlobalDownloadManager
    private val runtimeWiring by lazy {
        val audio = buildAudioDownloadCollaborators()
        val catalogEntry = DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog)
        GlobalDownloadManagerRuntimeWiring(audio, DownloadRuntimeDependencies(audio, catalogEntry))
    }
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private var previousJobs = emptySet<Job>()
    private val createdSongs = mutableListOf<SongItem>()

    @Before
    fun installFixture() {
        previousJobs = checkNotNull(manager.scope.coroutineContext[Job]).children.toSet()
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        val environment = mock(DownloadEnvironment::class.java)
        `when`(environment.applicationContext).thenReturn(fixture.context)
        `when`(environment.instrumentationTestActive).thenReturn(true)
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
            environment, mock(DownloadSourceServices::class.java),
            mock(DownloadLyricServices::class.java), mock(DownloadCredentials::class.java),
            mock(DownloadedPlaybackHost::class.java)))
        manager.clearBatchDownloadPresentation()
    }

    @After
    fun restoreFixture() = runBlocking<Unit> {
        try {
            checkNotNull(manager.scope.coroutineContext[Job]).children.filterNot { it in previousJobs }
                .toList().forEach { it.cancelAndJoin() }
            manager.taskStore.removeDownloadTasks(
                manager.taskStore.currentTasks()
                    .filter { task -> createdSongs.any { it.stableKey() == task.song.stableKey() } }
                    .associate { task -> task.song.stableKey() to task.attemptId }
            )
            manager.clearBatchDownloadPresentation()
        } finally {
            DownloadHosts.replaceForTest(previousHosts)
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }

    @Test
    fun `an operation alone settles its bound member without losing the attempt`() = runBlocking {
        val song = testSong(931L)
        val key = song.stableKey()
        val songs = listOf(song, testSong(932L))
        val identity = fixture.createBatch(songs)
        val request = fixture.enqueueBatchMembers(identity, listOf(song), attemptId = 17L).single()
        installPresentation(identity, songs)
        val bound = presentation().copy(
            memberAttemptIds = presentation().memberAttemptIds + (key to 17L),
            memberOperationIds = mapOf(key to request.operationId)
        )
        manager.batchPresentations.update { mapOf(PRESENTATION_ID to bound) }
        val jobs = checkNotNull(manager.scope.coroutineContext[Job])
        val before = jobs.children.toSet()
        suspend fun complete(operationId: String) {
            manager.batchPresentation.markBatchDownloadPresentationTerminal(
                key, null, BatchDownloadTerminalState.COMPLETED, operationId
            )
            withTimeout(10_000L) { jobs.children.filterNot { it in before }.toList().forEach { it.join() } }
        }

        complete("obsolete")
        assertNull(presentation().terminalStates[key])
        assertEquals(DownloadBatchMemberTerminal.NONE, fixture.member(identity, song).terminalBits)
        complete(request.operationId)
        assertEquals(BatchDownloadTerminalState.COMPLETED, presentation().terminalStates[key])
        assertEquals(17L, presentation().memberAttemptIds[key])
        assertEquals(DownloadBatchMemberTerminal.COMPLETED, fixture.member(identity, song).terminalBits)
    }

    @Test
    fun `retry exhaustion closes a pump handed member that was never bound in the presentation`() = runBlocking {
        val song = testSong(901L).also(createdSongs::add)
        val attempt = manager.taskStore.ensureDownloadTasks(listOf(song)).getValue(song.stableKey())
        manager.requestGenerationTracker.begin(listOf(song))
        val identity = fixture.createBatch(listOf(song))
        val request = fixture.enqueueBatchMembers(identity, listOf(song), state = "RUNNING", attemptId = attempt)
            .single()
        // 共享泵接管的成员只在 Room 里绑定 operation，展示里没有 attempt 和 operation
        installPresentation(identity, listOf(song))
        fixture.rewrite(request.operationId) { it.copy(retryCount = 2) }

        runtimeWiring.downloadOperationSettlement.deferRetryableDownloadFailure(
            fixture.context, song, request.operationId, attempt, null,
            RetryableDownloadFailureException(
                "source missing", networkUnavailable = false, errorCode = "DOWNLOAD_SOURCE_MISSING"
            )
        )

        assertEquals("INVALID", fixture.state(request.operationId))
        assertEquals(BatchDownloadTerminalState.FAILED, presentation().terminalStates[song.stableKey()])
        assertFalse(checkNotNull(currentProgress()).hasPendingSongs)
    }

    @Test
    fun `idle settlement closes members whose operations already settled and skips live tasks`() = runBlocking {
        val stalled = testSong(911L).also(createdSongs::add)
        val live = testSong(912L).also(createdSongs::add)
        val queued = testSong(913L).also(createdSongs::add)
        val identity = fixture.createBatch(listOf(stalled, live, queued))
        val requests = fixture.enqueueBatchMembers(identity, listOf(stalled, live, queued), attemptId = 5L)
        fixture.rewrite(requests[0].operationId) { it.copy(state = "INVALID") }
        fixture.rewrite(requests[1].operationId) { it.copy(state = "INVALID") }
        manager.taskStore.ensureDownloadTasks(listOf(live))
        installPresentation(identity, listOf(stalled, live, queued))

        val settlement = BatchMemberStallSettlement(
            DownloadBatchMemberSettlement(manager.batchPresentations, manager.taskStore, manager.batchPresentation)
        )
        val applied = settlement.settleStalled(fixture.context)

        assertEquals(1, applied)
        val terminals = presentation().terminalStates
        assertEquals(BatchDownloadTerminalState.FAILED, terminals[stalled.stableKey()])
        // 仍有任务卡的歌曲由它自己的回调收口，Room 已写终态也不提前改展示
        assertNull(terminals[live.stableKey()])
        assertNull(terminals[queued.stableKey()])
        assertEquals(DownloadBatchMemberTerminal.FAILED, fixture.member(identity, live).terminalBits)
        assertEquals(DownloadBatchMemberTerminal.NONE, fixture.member(identity, queued).terminalBits)
    }

    @Test
    fun `restart restores a batch whose last members failed without a persisted terminal as settled`() =
        runBlocking {
            val done = testSong(921L).also(createdSongs::add)
            val failed = testSong(922L).also(createdSongs::add)
            val identity = fixture.createBatch(listOf(done, failed), initiallyCompletedSongKeys = setOf(done.stableKey()))
            val request = fixture.enqueueBatchMembers(identity, listOf(failed), attemptId = 9L).single()
            fixture.rewrite(request.operationId) { it.copy(state = "INVALID") }

            runtimeWiring.downloadStartupStateRestore.restorePersistedBatchDownloadPresentations(fixture.context)

            assertEquals(DownloadBatchMemberTerminal.FAILED, fixture.member(identity, failed).terminalBits)
            // 全部成员已终态的批次不再作为开放批次恢复，进度卡不会重新出现
            assertNull(currentProgress())
        }

    private fun installPresentation(
        identity: DownloadBatchIdentity,
        songs: List<SongItem>
    ) {
        val presentation = BatchDownloadPresentationState(
            id = PRESENTATION_ID,
            memberAttemptIds = songs.associate { song -> song.stableKey() to null },
            batchId = identity.batchId,
            batchGeneration = identity.generation
        )
        manager.batchPresentations.update { mapOf(PRESENTATION_ID to presentation) }
    }

    private fun presentation(): BatchDownloadPresentationState =
        checkNotNull(manager.batchPresentations.presentations.value[PRESENTATION_ID])

    private fun currentProgress() = aggregateBatchDownloadProgress(
        manager.batchPresentations.presentations.value.values,
        manager.taskStore.currentTasks()
    )

    private companion object {
        const val PRESENTATION_ID = 4_242L
    }
}
