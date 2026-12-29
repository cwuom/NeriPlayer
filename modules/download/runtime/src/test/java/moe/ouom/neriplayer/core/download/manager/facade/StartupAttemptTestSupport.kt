package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.download.manager.batch.BatchMemberStallSettlement
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchMemberSettlement
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearRecovery
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadStartupStateRestore
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntimeTestSupport
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock

internal class StartupAttemptTestSupport(
    harness: DownloadClearTestHarness,
    scope: CoroutineScope,
    val scan: DownloadCatalogScan = mock(DownloadCatalogScan::class.java) {
        throw AssertionError("Unexpected catalog access during migration recovery")
    },
    recovery: DownloadClearRecovery = harness.manager.clearRecovery
) {
    private val manager = harness.manager
    private val runtime = DownloadRuntimeTestSupport()
    private val gate = manager.downloadAdmissionGate
    private val state = DownloadStartupRecoveryState()
    private val scheduling = mock(DownloadScheduling::class.java)
    val network = mock(DownloadNetworkRecoveryMonitor::class.java)
    val tasks = DownloadTaskStore(scope, progressEmitIntervalNs = 0L)
    val batches = DownloadBatchPresentationRegistry()
    private val restore = DownloadStartupStateRestore(
        manager.admission, BatchMemberStallSettlement(
            DownloadBatchMemberSettlement(batches, tasks, manager.batchPresentation)
        ),
        manager.batchPresentation, batches, manager.catalogPublication, manager.commitArtifacts,
        gate, manager.managedDownloadArtifactCoordinator, DownloadProgressCheckpointState(), scope, state,
        tasks, runtime.audio.cancellation, network, runtime.wiring.downloadNetworkPolicy,
        runtime.wiring.downloadPendingRecovery, runtime.dependencies.downloadRecoveryCandidates
    )
    private val startup = DownloadStartup(
        manager.activeDownloadOperationsFlow, manager.admission, manager.batchDownloadProgressFlow,
        manager.catalogPublication, scan, recovery, manager.commitArtifacts, gate,
        manager.downloadedSongDeletes, manager.legacyPreviewClipRecovery, manager.progressController,
        scheduling, scope, state, network, restore, runtime.wiring.downloadTaskClear,
        runtime.wiring.downloadArtifactRecovery
    )

    suspend fun run(context: Context, onWake: () -> Unit = {}) {
        doAnswer { onWake() }.`when`(scheduling).wakeStartupDownloadExecutionAfterProgressRestore(context, 1L)
        startup.runStartupRecoveryAttempt(context, checkNotNull(gate.openTicketOrNull()), 1L)
    }
}
