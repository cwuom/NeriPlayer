package moe.ouom.neriplayer.core.download.manager.batch

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.batch.prepare.DownloadBatchPreparation
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadDeleteWaitingTasks
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import org.mockito.Mockito.mock

internal fun GlobalDownloadManagerRuntimeWiring.batchStartupForTest(
    scope: CoroutineScope,
    scheduling: DownloadScheduling = mock(DownloadScheduling::class.java),
    presentation: DownloadBatchPresentation = GlobalDownloadManager.batchPresentation,
    waiting: DownloadDeleteWaitingTasks = GlobalDownloadManager.deleteWaitingTasks
): DownloadBatchStartup {
    val manager = GlobalDownloadManager
    return DownloadBatchStartup(
        admission = manager.admission,
        batchPresentation = presentation,
        batchPresentations = manager.batchPresentations,
        batchRequests = manager.batchRequests,
        cancellationRecovery = manager.cancellationRecovery,
        catalogDeletion = manager.catalogDeletion,
        catalogPublication = mock(DownloadCatalogPublication::class.java),
        deleteWaitingTasks = waiting,
        downloadCancellation = manager.downloadCancellation,
        networkPolicy = DownloadNetworkPolicyState(),
        scheduling = scheduling,
        scope = scope,
        taskStore = manager.taskStore,
        downloadBatchHostScheduling = downloadBatchHostScheduling,
        downloadBatchFinalizationLookup = downloadBatchFinalizationLookup,
        // 只观察启动阶段写入的队列，避免宿主继续消费
        downloadBatchPreparation = mock(DownloadBatchPreparation::class.java),
        batchDownloadStartupGate = BatchDownloadStartupGate()
    )
}
