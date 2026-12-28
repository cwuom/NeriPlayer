package moe.ouom.neriplayer.core.download.manager.batch

import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClear
import moe.ouom.neriplayer.core.download.manager.batch.clear.DownloadTaskClearConvergence
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.manager.wiring.buildDownloadTaskCancellation
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import org.mockito.Mockito.mock

/** 只执行请求的这一轮，避免自动重试抢先改写持久状态 */
internal fun DownloadClearTestHarness.singleClearRound(
    retryFence: DownloadClearFence? = null
): DownloadTaskClear {
    val audio = buildAudioDownloadCollaborators()
    val gate = DownloadAdmissionGate()
    val tasks = DownloadTaskStore(manager.scope, 0L)
    val state = DownloadClearState<DownloadClearSettlement>(manager.scope)
    val progress = DownloadClearProgress(state) { context }
    val fence = retryFence ?: DownloadClearFence(manager.clearCoordinator, gate, state, tasks)
    val recovery = mock(DownloadClearRecovery::class.java)
    val convergence = DownloadTaskClearConvergence(
        manager.clearCoordinator, fence, progress, recovery, gate, manager.downloadCancellation,
        state, tasks, audio.cancellation,
        buildDownloadTaskCancellation(audio, manager.catalogArtifacts, manager.clearCoordinator, manager.commitArtifacts)
    )
    return DownloadTaskClear(
        DownloadBatchPresentationRegistry(), mock(DownloadCatalogPublication::class.java),
        manager.clearCoordinator, fence, progress, recovery, gate, state,
        DownloadNetworkPolicyState(), DownloadProgressCheckpointState(), mock(DownloadScheduling::class.java),
        manager.scope, tasks, convergence
    )
}

internal suspend fun Job.awaitClearRound() {
    withTimeout(10_000L) { join() }
    check(!isCancelled) { "Clear round was cancelled" }
}
