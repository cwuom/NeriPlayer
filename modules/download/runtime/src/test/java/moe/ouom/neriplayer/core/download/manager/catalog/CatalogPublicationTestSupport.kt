package moe.ouom.neriplayer.core.download.manager.catalog

import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState

internal fun catalogRuntime(
    scope: CoroutineScope,
    catalog: DownloadedSongCatalogState,
    publication: DownloadCatalogPublication
) = DownloadRuntime(
    scope = scope,
    executionState = DownloadExecutionState(1, 1, 0L),
    downloadCancellation = DownloadCancellationState(),
    downloadedSongCatalog = catalog,
    catalogPublication = publication,
    audioOperations = { error("Unexpected audio operation") },
    assetEnrichmentCoordinator = AssetEnrichmentCoordinator(scope),
    optimisticCatalogEntry = DownloadOptimisticCatalogEntry(catalog)
)

internal fun <T> DownloadedSongCatalogState.publishWhileContended(
    competingWrite: () -> T,
    currentWrite: () -> Unit
): T {
    val task = FutureTask<T> { competingWrite() }
    val writer = Thread({ task.run() }, "catalog writer")
    try {
        synchronized(mutationLock) {
            writer.start()
            // 等另一方进入锁竞争，确保它在这次发布之后才能提交
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (writer.state != Thread.State.BLOCKED && !task.isDone) {
                check(System.nanoTime() < deadline) { "Catalog writer did not reach publication" }
                Thread.yield()
            }
            currentWrite()
        }
    } finally {
        writer.join(10_000L)
    }
    return task.get(10, TimeUnit.SECONDS)
}
