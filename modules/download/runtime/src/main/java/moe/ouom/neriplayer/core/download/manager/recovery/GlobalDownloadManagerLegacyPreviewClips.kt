package moe.ouom.neriplayer.core.download.manager.recovery

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.FinalizedDownloadedAudioProbe
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.catalog.preview.LegacyPreviewClipCheckCodec
import moe.ouom.neriplayer.core.download.catalog.preview.legacyPreviewClipCandidate
import moe.ouom.neriplayer.core.download.catalog.preview.legacyPreviewClipSizes
import moe.ouom.neriplayer.core.download.catalog.preview.runLegacyPreviewClipPass
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity

internal class LegacyPreviewClips(
    private val scope: CoroutineScope,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val admission: DownloadAdmission,
    private val port: LegacyPreviewClipsPort
) {
    /**
     * 旧版把网易云试听片段当作完整歌曲保存；这里只做标记，不改动音频文件和 sidecar
     *
     * 每个文件只探测一次真实时长，结果按引用和大小记录，重新下载后自动失效
     */
    fun markLegacyPreviewClipsFromRoot(
        context: Context,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ) {
        val appContext = context.applicationContext
        if (!startupRecoveryState.legacyPreviewClipCheck.tryBegin()) {
            return
        }
        scope.launch {
            try {
                if (
                    admissionTicket == null ||
                        !admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)
                ) {
                    return@launch
                }
                checkLegacyPreviewClips(appContext)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(TAG, "旧版下载试听片段检查失败，等待下次启动: ${error.message}")
            } finally {
                startupRecoveryState.legacyPreviewClipCheck.finish()
            }
        }
    }

    private suspend fun checkLegacyPreviewClips(context: Context) {
        val dao = NeriUserDataDatabase.getInstance(context).syncMetadataDao()
        val stored = LegacyPreviewClipCheckCodec.decode(
            dao.getMigrationMetadata(LegacyPreviewClipCheckCodec.METADATA_KEY)?.value
        )
        downloadedSongCatalog.updateLegacyPreviewClips(legacyPreviewClipSizes(stored))
        val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(
            context = context,
            forceRefresh = false
        )
        val audioByReference = snapshot.audioEntries.associateBy { it.reference }
        val result = runLegacyPreviewClipPass(
            stored = stored,
            candidates = snapshot.audioEntries.takeIf { snapshot.rootEntriesComplete }?.mapNotNull { audio ->
                metadataForAudioEntry(snapshot, audio)?.let { metadata ->
                    legacyPreviewClipCandidate(audio.reference, audio.sizeBytes, metadata)
                }
            },
            probeDurationMs = { reference ->
                audioByReference[reference]?.let { audio -> port.inspectFinalizedDownloadedAudio(context, audio).durationMs }
            }
        )
        if (result.changed) {
            dao.upsertMigrationMetadata(
                MigrationMetadataEntity(
                    key = LegacyPreviewClipCheckCodec.METADATA_KEY,
                    value = LegacyPreviewClipCheckCodec.encode(result.checks),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        val previewClips = legacyPreviewClipSizes(result.checks)
        downloadedSongCatalog.updateLegacyPreviewClips(previewClips)
        NPLogger.d(
            TAG,
            "旧版下载试听片段检查: probed=${result.probedCount}, previewClips=${previewClips.size}, " +
                "remaining=${result.remainingCount}"
        )
    }
}

internal interface LegacyPreviewClipsPort {
    suspend fun inspectFinalizedDownloadedAudio(context: Context, audio: StoredEntry): FinalizedDownloadedAudioProbe
}
