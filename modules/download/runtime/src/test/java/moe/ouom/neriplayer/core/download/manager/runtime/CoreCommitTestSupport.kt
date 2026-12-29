package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import java.io.File
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactMutationResult
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCoreCommit
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal class CoreCommitTestSupport(
    private val context: Context,
    private val request: DownloadExecutionRequest,
    val file: File
) {
    private val manager = GlobalDownloadManager
    private val audio = buildAudioDownloadCollaborators()
    private val key = request.song.stableKey()
    private val execution = DownloadExecutionState(1, 1, 1L)
    val admission = mock(DownloadAdmission::class.java)
    val ownsCore get() = audio.operationRegistry.isCoreCommitted(request.operationId)
    val task get() = requireNotNull(manager.taskStore.findTask(key))
    var queued = false
        private set

    fun releaseLease() = execution.releaseArtifactLease(key, request.artifactLeaseId)

    suspend fun commit(
        result: ManagedDownloadArtifactMutationResult = ManagedDownloadArtifactMutationResult.APPLIED,
        current: (String?) -> Boolean = { true }
    ) {
        val attempt = requireNotNull(request.attemptId)
        manager.taskStore.ensureDownloadTasks(listOf(request.song), DownloadStatus.DOWNLOADING, mapOf(key to attempt))
        execution.bindArtifactLease(key, request.artifactLeaseId)
        val ticket = requireNotNull(manager.downloadAdmissionGate.openTicketOrNull())
        for (id in listOf(null, request.operationId)) {
            `when`(admission.isDownloadAdmissionTicketCurrent(context, ticket, key, id)).thenAnswer { current(id) }
        }
        var epoch: Long? = null
        val queue = mock(AssetEnrichmentCoordinator::class.java) {
            queued = true
            // 队列拒绝后阻止共享 Worker 接管测试数据库
            epoch = PersistentDownloadClearFenceStore.beginClear()
            null
        }
        val updates = DownloadRuntimeDependencies(audio, DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog))
        val commit = DownloadCoreCommit(
            admission, queue, audio.cancellation, audio.operationRegistry, mock(AudioDownloadReferences::class.java),
            manager.catalogArtifacts, manager.catalogPublication, manager.corePublicationCoordinator,
            manager.corePublicationRecovery, manager.downloadedAudioMetadataStore, manager.enrichment, execution,
            mock(ManagedDownloadArtifactCoordinator::class.java) { result },
            mock(DownloadExistingAudio::class.java), updates.downloadTaskPresentationUpdates
        )
        file.writeBytes(ByteArray(64))
        try {
            commit.completeCoreDownloadAndEnqueueEnrichment(
                context, request.song, ManagedDownloadStoredEntryMapper.fromFile(file),
                DownloadedAudioMetadata(operationId = request.operationId, artifactState = "CORE_COMMITTED"),
                request.artifactLeaseId, attempt, operationId = null, allowMissingTask = true,
                directoryMutationLeaseOwned = false, directoryUri = null, admissionTicket = ticket
            )
        } finally {
            epoch?.let { PersistentDownloadClearFenceStore.abandonUnpersistedRequestIfCurrent(context, it) }
            manager.progressCheckpoints.latestProgressStore.remove("$key#$attempt")
            manager.progressCheckpoints.latestProgressStore.remove(request.operationId)
        }
    }
}
