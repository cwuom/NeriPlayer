package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.DownloadedSongDeleteSession
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.manager.catalog.DeleteRecoveryCatalog
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeleteFiles
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletion
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletionPort
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import org.mockito.Mockito.mock

internal class FullDeleteTestSupport(harness: DownloadClearTestHarness) :
    DownloadCatalogDeletionPort, AutoCloseable {
    private val manager = harness.manager
    private val context = harness.context
    private val dispatcher = StandardTestDispatcher()
    val scope = CoroutineScope(dispatcher)
    private val audio = buildAudioDownloadCollaborators()
    private val persistence = DownloadCatalogPersistenceState<FastIndexPersistenceRequest>()
    private val deletes = DownloadedSongDeleteState()
    val clear = DownloadClearState<DownloadClearSettlement>(scope)
    val catalog = DownloadedSongCatalogState()
    val scan = mock(DownloadCatalogScan::class.java)
    val file = File(ManagedDownloadRootResolver.defaultRootDirectory(context), "Delete.mp3").apply {
        parentFile?.mkdirs()
        writeText("audio")
    }
    val song = DownloadedSong(42L, "Delete", "Artist", "Album", file.absolutePath, file.length(), 1L)
    val intents = PersistentDownloadedSongDeleteIntentStore
    val cancellations = mutableListOf<Pair<DownloadClearPurpose, Boolean>>()
    private val publication = DownloadCatalogPublication(
        scope, catalog, deletes, persistence, manager.downloadedSongCatalogStore,
        mock(DownloadCatalogPublicationPort::class.java)
    )
    val recovery = recoveryIn(scope)

    fun recoveryIn(recoveryScope: CoroutineScope) = DownloadClearRecovery(
        recoveryScope, manager.assetEnrichmentCoordinator, audio.operationRegistry, persistence,
        publication, scan, manager.clearCoordinator, manager.clearFence, DeleteRecoveryCatalog(catalog, publication),
        clear, catalog, deletes, manager.managedDownloadArtifactCoordinator, mock(DownloadScheduling::class.java),
        object : DownloadClearRecoveryPort {
            override fun requestAllDownloadTaskCancellation(purpose: DownloadClearPurpose, forceConvergence: Boolean) =
                this@FullDeleteTestSupport.requestAllDownloadTaskCancellation(purpose, forceConvergence)
        }
    )
    val deletion = DownloadCatalogDeletion(
        manager.scope, publication, recovery, DownloadAdmissionGate(), catalog, deletes, manager.scheduling, this
    )

    fun saveIntent() {
        check(intents.begin(context, ManagedDownloadStorage.currentSnapshotCacheKey(context), listOf(song)))
    }

    fun blockIntentUpdateAt(phase: DownloadedSongDeletePhase): List<File> {
        val audio = File(file.parentFile, "Late.mp3")
        val metadata = File(file.parentFile, "Late.mp3.npmeta.json")
        // 在进度发布的线程上插入刚落盘的音频，确保下一轮快照能看到它
        scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            deletes.progress.first { it?.phase == phase }
            audio.writeText("late audio")
            metadata.writeText("""{"stableKey":"late","name":"Late","audioFileName":"Late.mp3","downloadFinalized":true}""")
            val intent = File(context.filesDir, "downloaded_song_delete_intent_v1.json")
            check(intent.isFile)
            intent.writeText("{")
        }
        return listOf(audio, metadata)
    }

    /** 非空目录无法删除，用来代替一直删不掉的音频 */
    fun keepAudioUndeletable() {
        scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            deletes.progress.first { it?.phase == DownloadedSongDeletePhase.DELETING_REFERENCES }
            check(file.delete() && file.mkdir() && File(file, "held").createNewFile())
        }
    }

    override fun requestAllDownloadTaskCancellation(purpose: DownloadClearPurpose, forceConvergence: Boolean): Job {
        cancellations += purpose to forceConvergence
        return Job().apply { complete() }
    }

    override suspend fun deleteDownloadedSongsOnIo(appContext: Context, session: DownloadedSongDeleteSession) =
        DownloadCatalogDeleteFiles(
            audio.operationRegistry, deletion, persistence, publication, scan, manager.clearCoordinator,
            manager.clearFence, recovery, catalog, manager.managedDownloadArtifactCoordinator,
            manager.taskStore, mock(DownloadTaskCancellation::class.java)
        ).deleteDownloadedSongsOnIo(appContext, session)

    override fun resetDownloadedSongDeleteFailureDismissal(context: Context) = Unit
    override fun scheduleDeleteCleanupRetry(context: Context, songKeys: Collection<String>, admissionTicket: Long?) = Unit

    fun runRecovery() = dispatcher.scheduler.advanceUntilIdle()
    fun runReadyWork() = dispatcher.scheduler.runCurrent()

    override fun close() {
        intents.clear(context)
        scope.cancel()
        dispatcher.scheduler.runCurrent()
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }
}
