package moe.ouom.neriplayer.core.download.execution.persistence

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadExecutionRoomBatchSettlementTest {
    private val fixture = DownloadExecutionRoomFixture()

    @After
    fun closeFixture() = fixture.close()

    @Test
    fun `operation states that no executor advances map to member terminals`() {
        assertEquals(DownloadBatchMemberTerminal.FAILED, batchMemberTerminalForOperationState(null))
        assertEquals(DownloadBatchMemberTerminal.FAILED, batchMemberTerminalForOperationState("INVALID"))
        assertEquals(
            DownloadBatchMemberTerminal.FAILED,
            batchMemberTerminalForOperationState("METADATA_ACTION_REQUIRED")
        )
        assertEquals(DownloadBatchMemberTerminal.CANCELLED, batchMemberTerminalForOperationState("CANCELLED"))
        assertEquals(DownloadBatchMemberTerminal.COMPLETED, batchMemberTerminalForOperationState("COMPLETED"))
        listOf(
            "PENDING_QUEUE", "QUEUED", "RETRYABLE", "RUNNING", "COMMITTING", "CORE_COMMITTED",
            "ASSETS_ENRICHING", "DEGRADED_COMPLETE", "FINALIZED", "STOPPED", "CANCEL_REQUESTED",
            WAITING_STORAGE_MUTATION_OPERATION_STATE
        ).forEach { state ->
            assertEquals(state, DownloadBatchMemberTerminal.NONE, batchMemberTerminalForOperationState(state))
        }
    }

    @Test
    fun `open batch members whose operation already settled are closed once`() = runBlocking {
        val songs = (1L..5L).map { id -> testSong(id) }
        val identity = fixture.createBatch(songs)
        val requests = fixture.enqueueBatchMembers(identity, songs, attemptId = 7L)
        fixture.rewrite(requests[0].operationId) { it.copy(state = "INVALID") }
        fixture.rewrite(requests[1].operationId) { it.copy(state = "CANCELLED") }
        fixture.rewrite(requests[2].operationId) { it.copy(state = "COMPLETED") }
        fixture.operationDao.delete(requests[4].operationId)

        val settled = DownloadExecutionRoomStore.settleOpenBatchMembersWithSettledOperations(
            context = fixture.context,
            database = fixture.database
        )

        assertEquals(
            mapOf(
                songs[0].stableKey() to DownloadBatchMemberTerminal.FAILED,
                songs[1].stableKey() to DownloadBatchMemberTerminal.CANCELLED,
                songs[2].stableKey() to DownloadBatchMemberTerminal.COMPLETED,
                songs[4].stableKey() to DownloadBatchMemberTerminal.FAILED
            ),
            settled.associate { it.stableKey to it.terminalBits }
        )
        assertTrue(settled.all { it.identity == identity })
        assertEquals(1000, fixture.member(identity, songs[2]).maxFractionMilli)
        // 仍可被共享泵推进的成员不能被提前收口
        assertEquals(DownloadBatchMemberTerminal.NONE, fixture.member(identity, songs[3]).terminalBits)
        assertTrue(fixture.batchStateBits(identity) and DownloadBatchState.OPEN != 0)
        assertTrue(
            DownloadExecutionRoomStore.settleOpenBatchMembersWithSettledOperations(
                context = fixture.context,
                database = fixture.database
            ).isEmpty()
        )
    }

    @Test
    fun `settling the last pending member completes the batch`() = runBlocking {
        val songs = listOf(testSong(11L), testSong(12L))
        val identity = fixture.createBatch(songs)
        val requests = fixture.enqueueBatchMembers(identity, songs, attemptId = 3L)
        DownloadExecutionRoomStore.markBatchMembersForOperation(
            context = fixture.context,
            operationId = requests[0].operationId,
            stableKey = songs[0].stableKey(),
            attemptId = 3L,
            terminalBits = DownloadBatchMemberTerminal.COMPLETED,
            database = fixture.database
        )
        fixture.rewrite(requests[1].operationId) { it.copy(state = "INVALID") }

        DownloadExecutionRoomStore.settleOpenBatchMembersWithSettledOperations(
            context = fixture.context,
            database = fixture.database
        )

        val stateBits = fixture.batchStateBits(identity)
        assertEquals(DownloadBatchState.COMPLETED, stateBits and DownloadBatchState.COMPLETED)
        assertEquals(0, stateBits and DownloadBatchState.OPEN)
        assertEquals(
            mapOf(
                songs[0].stableKey() to DownloadBatchMemberTerminal.COMPLETED,
                songs[1].stableKey() to DownloadBatchMemberTerminal.FAILED
            ),
            DownloadExecutionRoomStore.readBatchMemberTerminals(fixture.context, identity, fixture.database)
        )
    }

    @Test
    fun `reading terminals of an unknown batch returns null`() = runBlocking {
        assertNull(
            DownloadExecutionRoomStore.readBatchMemberTerminals(
                context = fixture.context,
                identity = DownloadExecutionRoomStore.DownloadBatchIdentity("missing", 99L),
                database = fixture.database
            )
        )
    }
}
