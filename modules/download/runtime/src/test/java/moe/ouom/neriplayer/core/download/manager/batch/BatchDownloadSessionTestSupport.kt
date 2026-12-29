package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import moe.ouom.neriplayer.core.download.BatchDownloadSession
import moe.ouom.neriplayer.core.download.FinalizationRecoverySnapshotCache
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.prepare.DownloadBatchPreparation
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerNetworkPolicyPort
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import org.mockito.Mockito.mock
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Resetter

internal const val BATCH_HOST_CLASS = "moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost"

internal fun restoreRecoverySnapshot(previous: FinalizationRecoverySnapshotCache?) {
    val state = GlobalDownloadManager.startupRecoveryState
    val current = state.finalizationRecoverySnapshotCache ?: return
    if (current === previous) return
    // 缓存没有清空接口，空目录键不会命中实际下载目录
    state.storeFinalizationRecoverySnapshot(previous ?: current.copy(cacheKey = "", snapshot = null))
}

internal fun writeFormalAudio(context: Context, song: SongItem): StoredEntry {
    val root = ManagedDownloadStorage.resolveRootBlocking(context) as ManagedDownloadRootHandle.FileRoot
    root.dir.mkdirs()
    val file = File(root.dir, ManagedDownloadStorage.buildCandidateBaseNames(song).first() + ".m4a")
    val sample = "/download/finalized-audio/flac-in-mp4.m4a"
    requireNotNull(ManagedDownloadStorage::class.java.getResourceAsStream(sample)).use { input ->
        file.outputStream().use { input.copyTo(it) }
    }
    return StoredEntry(file.name, file.absolutePath, file.toURI().toString(), file.absolutePath,
        file.length(), file.lastModified())
}

internal suspend fun BatchDownloadSession.captureCommittedAudio(song: SongItem): StoredEntry {
    val coordinator = GlobalDownloadManager.managedDownloadArtifactCoordinator
    val key = song.stableKey()
    val lease = operationRequestsBySongKey.getValue(key).artifactLeaseId
    val audio = writeFormalAudio(context, song)
    coordinator.claim(context, song, leaseOwnerId = lease)
    check(coordinator.markCoreCommitted(context, song, audio, lease).isApplied)
    artifactClaims[key] = coordinator.claim(context, song, leaseOwnerId = lease)
    return audio
}

@Implements(value = DefaultDownloadExecutionHost::class, isInAndroidSdk = false)
class BatchHostShadow {
    @Implementation
    fun schedule(context: Context, request: DownloadExecutionRequest): DownloadExecutionSchedule {
        requests.add(request)
        return onSchedule(context, request)
    }

    @Implementation
    fun isExecuting(operationId: String): Boolean = operationId in executing

    companion object {
        val requests = CopyOnWriteArrayList<DownloadExecutionRequest>()
        var executing = emptySet<String>()
        private val accept = { _: Context, _: DownloadExecutionRequest ->
            DownloadExecutionSchedule.Scheduled(DownloadExecutionSchedule.Backend.FOREGROUND_WORK)
        }
        var onSchedule: (Context, DownloadExecutionRequest) -> DownloadExecutionSchedule = accept

        @JvmStatic
        @Resetter
        fun reset() {
            requests.clear()
            executing = emptySet()
            onSchedule = accept
        }
    }
}

internal fun GlobalDownloadManagerRuntimeWiring.batchPreparationForTest(
    admission: DownloadAdmission
): DownloadBatchPreparation {
    val manager = GlobalDownloadManager
    return DownloadBatchPreparation(
        admission, manager.batchPresentation, manager.batchPresentations, manager.batchRequests,
        mock(DownloadCatalogPublication::class.java), manager.downloadRuntime, manager.executionState,
        manager.managedDownloadArtifactCoordinator, manager.networkPolicy, manager.requestGenerationTracker,
        manager.taskStore, downloadBatchRecovery, downloadBatchHostScheduling,
        GlobalDownloadManagerNetworkPolicyPort, downloadBatchArtifactPreparation
    )
}

internal suspend fun queuedBatchSession(
    context: Context,
    songs: List<SongItem>,
    state: String = "QUEUED",
    preloadRequests: Boolean = true
): BatchDownloadSession {
    val manager = GlobalDownloadManager
    val identity = DownloadExecutionRoomStore.createBatchSnapshot(context, songs)
    val requests = songs.associate { song ->
        song.stableKey() to request(song, attemptId = song.id, requiresWifiNetwork = false, batch = identity)
    }
    requests.values.forEach { DownloadExecutionRoomStore.upsert(context, it, state) }
    check(DownloadExecutionRoomStore.attachBatchIdentity(context, identity, requests.values) == requests.size)
    val presentationId = manager.batchPresentations.nextPresentationId()
    manager.batchPresentations.bindDurableIdentity(presentationId, identity)
    manager.batchPresentation.beginBatchDownloadPresentation(songs, presentationId)
    return BatchDownloadSession(
        context = context,
        requestedSongs = songs,
        sourceSongCount = songs.size,
        cleanupBeforeStart = false,
        requestGeneration = manager.requestGenerationTracker.begin(songs).generation,
        admissionTicket = manager.downloadAdmissionGate.ticket(),
        deferForNetworkPolicy = false,
        userInitiated = true,
        operationIdsBySongKey = requests.mapValues { it.value.operationId },
        operationRequestsBySongKey = if (preloadRequests) requests else emptyMap(),
        batchPresentationId = presentationId,
        durableBatchIdentity = identity
    )
}
