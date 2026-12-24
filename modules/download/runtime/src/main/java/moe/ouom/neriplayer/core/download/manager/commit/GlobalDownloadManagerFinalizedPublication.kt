package moe.ouom.neriplayer.core.download.manager.commit

import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.net.toUri
import com.kyant.taglib.TagLib
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.FinalizedDownloadedAudioProbe
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.batch.request.forgetPendingDownloadQueueEntriesForOperation
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.expectedDownloadedAudioDurationMs
import moe.ouom.neriplayer.core.download.policy.finalizedTemporaryWriteTargetNames
import moe.ouom.neriplayer.core.download.policy.verifyDownloadedArtifactIntegrity
import moe.ouom.neriplayer.core.download.presentation.shouldApplyTaskMutation
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedArtifactIntegrityResult
import moe.ouom.neriplayer.data.model.download.DownloadedArtifactReferenceState
import moe.ouom.neriplayer.data.model.download.execution.FinalizedDownloadPublicationResult

internal suspend fun inspectFinalizedDownloadedAudio(
    context: Context,
    audio: StoredEntry
): FinalizedDownloadedAudioProbe {
    if (!ManagedDownloadStorage.hasReadableContent(context, audio)) {
        return FinalizedDownloadedAudioProbe(readable = false, durationMs = null)
    }
    val playbackUri = ManagedDownloadStorage.resolveStoredEntryPlaybackUri(audio)
        ?.toUri()
        ?: return FinalizedDownloadedAudioProbe(readable = false, durationMs = null)
    return withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        val extractorProbe = try {
            extractor.setDataSource(context, playbackUri, null)
            val audioDurationsUs = (0 until extractor.trackCount).mapNotNull { index ->
                val format = extractor.getTrackFormat(index)
                val hasAudioTrack = format.getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/", ignoreCase = true) == true
                if (!hasAudioTrack) {
                    null
                } else if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0L }
                } else {
                    0L
                }
            }
            FinalizedDownloadedAudioProbe(
                readable = audioDurationsUs.isNotEmpty(),
                durationMs = audioDurationsUs.maxOrNull()?.takeIf { it > 0L }?.div(1_000L)
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "最终音频平台解析失败，继续容器校验: " +
                    "audio=${audio.logicalName}, error=${error.javaClass.simpleName}: ${error.message}",
                error
            )
            FinalizedDownloadedAudioProbe(readable = false, durationMs = null)
        } finally {
            runCatching { extractor.release() }
        }
        val containerProperties = try {
            context.contentResolver.openFileDescriptor(playbackUri, "r")?.use { descriptor ->
                TagLib.getAudioProperties(descriptor.dup().detachFd())
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "最终音频 TagLib 解析失败，继续备用校验: " +
                    "audio=${audio.logicalName}, error=${error.javaClass.simpleName}: ${error.message}",
                error
            )
            null
        }
        val containerHasAudio = containerProperties?.let {
            it.length > 0 && it.sampleRate > 0 && it.channels > 0
        } == true
        // MP3 extractor 可能用文件大小和首帧码率估算，可信音频属性的时长优先
        val containerDurationMs = containerProperties?.length?.toLong()
            ?.takeIf { it > 0L && containerHasAudio }
        val mp4DurationMs = if (extractorProbe.durationMs == null && !containerHasAudio) {
            try {
                readFinalizedMp4AudioDuration(context, playbackUri)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "最终音频 MP4 备用解析失败，继续平台元数据校验: " +
                        "audio=${audio.logicalName}, error=${error.javaClass.simpleName}: ${error.message}",
                    error
                )
                null
            }
        } else {
            null
        }
        val durationMs = containerDurationMs ?: extractorProbe.durationMs ?: mp4DurationMs
            ?: readFinalizedAudioDuration(context, playbackUri)
        FinalizedDownloadedAudioProbe(
            readable = extractorProbe.readable || containerHasAudio || durationMs != null,
            durationMs = durationMs
        )
    }
}

internal fun readFinalizedAudioDuration(context: Context, playbackUri: Uri): Long? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, playbackUri)
        if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") {
            return null
        }
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        null
    } finally {
        runCatching { retriever.release() }
    }
}

internal fun isReadableManagedDownloadReference(
    context: Context,
    reference: String?
): Boolean {
    val normalizedReference = reference?.trim()?.takeIf(String::isNotBlank) ?: return false
    return ManagedDownloadReferenceLookup.inspect(context, normalizedReference) is
        ManagedDownloadReferenceLookup.Result.Present
}

internal class DownloadFinalizedPublication(
    private val admission: DownloadAdmission,
    private val audioOperations: AudioDownloadOperationRegistry,
    private val audioReferences: AudioDownloadReferences,
    private val batchRequests: DownloadBatchRequests,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val completedAudioReferences: AudioDownloadReferenceRegistry,
    private val corePublicationCoordinator: DownloadCorePublicationCoordinator,
    private val downloadRuntime: DownloadRuntime,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val taskStore: DownloadTaskStore,
    private val taskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun verifyFinalizedDownloadedArtifactForPublication(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences?
    ): DownloadedArtifactIntegrityResult {
        val metadata = downloadedAudioMetadataStore.read(context, audio)
        val effectiveSidecars = sidecarReferences ?: DownloadedSidecarReferences(
            coverReference = metadata?.coverPath,
            lyricReference = metadata?.lyricPath,
            translatedLyricReference = metadata?.translatedLyricPath,
            romanizedLyricReference = metadata?.romanizedLyricPath,
            expectedCover = !metadata?.coverPath.isNullOrBlank() ||
                AudioDownloadTransferPolicy.buildCoverDownloadCandidateUrls(song).isNotEmpty(),
            expectedLyric = !metadata?.lyricPath.isNullOrBlank() ||
                !song.matchedLyric.isNullOrBlank() ||
                !song.originalLyric.isNullOrBlank(),
            expectedTranslatedLyric = !metadata?.translatedLyricPath.isNullOrBlank() ||
                !song.matchedTranslatedLyric.isNullOrBlank() ||
                !song.originalTranslatedLyric.isNullOrBlank(),
            expectedRomanizedLyric = !metadata?.romanizedLyricPath.isNullOrBlank() ||
                !song.matchedRomanizedLyric.isNullOrBlank() ||
                !song.originalRomanizedLyric.isNullOrBlank()
        )
        val audioProbe = inspectFinalizedDownloadedAudio(context, audio)
        NPLogger.d(
            TAG,
            "最终音频时长校验: operationId=${metadata?.operationId}, " +
                "expectedMs=${expectedDownloadedAudioDurationMs(song, metadata)}, " +
                "catalogMs=${song.durationMs}, actualMs=${audioProbe.durationMs}, " +
                "readable=${audioProbe.readable}"
        )
        val references = DownloadedArtifactReferenceState(
            audioReadable = audioProbe.readable,
            audioDurationMs = audioProbe.durationMs,
            coverReadable = isReadableManagedDownloadReference(
                context,
                metadata?.coverPath
            ),
            originalLyricReadable = isReadableManagedDownloadReference(
                context,
                metadata?.lyricPath
            ),
            translatedLyricReadable = isReadableManagedDownloadReference(
                context,
                metadata?.translatedLyricPath
            ),
            romanizedLyricReadable = isReadableManagedDownloadReference(
                context,
                metadata?.romanizedLyricPath
            )
        )
        return verifyDownloadedArtifactIntegrity(
            song = song,
            metadata = metadata,
            references = references,
            expectCover = effectiveSidecars.expectedCover,
            expectOriginalLyric = effectiveSidecars.expectedLyric,
            expectTranslatedLyric = effectiveSidecars.expectedTranslatedLyric,
            expectRomanizedLyric = effectiveSidecars.expectedRomanizedLyric
        )
    }

    internal suspend fun demoteFinalizedMetadataForIntegrityRecovery(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences?,
        operationId: String?
    ) {
        val metadata = downloadedAudioMetadataStore.read(context, audio)
        val recoverySidecars = sidecarReferences ?: DownloadedSidecarReferences(
            coverReference = metadata?.coverPath,
            lyricReference = metadata?.lyricPath,
            translatedLyricReference = metadata?.translatedLyricPath,
            romanizedLyricReference = metadata?.romanizedLyricPath,
            expectedCover = !metadata?.coverPath.isNullOrBlank() ||
                AudioDownloadTransferPolicy.buildCoverDownloadCandidateUrls(song).isNotEmpty(),
            expectedLyric = !metadata?.lyricPath.isNullOrBlank() ||
                !song.matchedLyric.isNullOrBlank() || !song.originalLyric.isNullOrBlank(),
            expectedTranslatedLyric = !metadata?.translatedLyricPath.isNullOrBlank() ||
                !song.matchedTranslatedLyric.isNullOrBlank() ||
                !song.originalTranslatedLyric.isNullOrBlank(),
            expectedRomanizedLyric = !metadata?.romanizedLyricPath.isNullOrBlank() ||
                !song.matchedRomanizedLyric.isNullOrBlank() ||
                !song.originalRomanizedLyric.isNullOrBlank()
        )
        val persisted = downloadedAudioMetadataStore.persist(
            context = context,
            audio = audio,
            song = song,
            existingMetadataHint = metadata,
            sidecarReferences = recoverySidecars,
            downloadFinalized = false,
            metadataEmbeddingState = metadata?.metadataEmbeddingState,
            resolveExistingSidecars = false,
            artifactStateOverride = ManagedDownloadArtifactState.DEGRADED_COMPLETE.name,
            operationId = operationId
        )
        if (!persisted) {
            NPLogger.w(
                TAG,
                "最终完整性校验失败后无法降级 metadata，保留下一次恢复重试: " +
                    "song=${song.name}, operationId=$operationId"
            )
        }
    }

    internal suspend fun publishFinalizedDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences?,
        expectedAttemptId: Long?,
        operationId: String?,
        expectedArtifactLeaseId: String?,
        allowMissingTask: Boolean,
        admissionTicket: Long? = null
    ): FinalizedDownloadPublicationResult {
        if (!DownloadExecutionRoomStore.isArtifactRecoveryAllowed(
                context, operationId, respectRetryDeadline = false
            )
        ) return FinalizedDownloadPublicationResult.STALE
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = operationId
                )
        ) {
            NPLogger.d(
                TAG,
                "最终发布票据已失效，由当前代次接管: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return FinalizedDownloadPublicationResult.STALE
        }
        val songKey = song.stableKey()
        val currentTask = taskStore.findTask(songKey)
        if (
            (currentTask == null && !allowMissingTask) ||
                (currentTask != null && !shouldApplyTaskMutation(currentTask, expectedAttemptId))
        ) {
            NPLogger.d(
                TAG,
                "跳过过期下载最终发布: song=${song.name}, " +
                    "expectedAttemptId=$expectedAttemptId"
            )
            return FinalizedDownloadPublicationResult.STALE
        }
        val terminalTemporaryWriteTargets =
            finalizedTemporaryWriteTargetNames(
                audioName = storedAudio.logicalName,
                pendingAudioName = storedAudio.name
            )
        // 并发恢复可能仍持有旧 pending 引用，而主流程已经发布并写入了内嵌标签
        // 先复用正式目录中的同一首音频，避免用写标签前的大小误判发布失败
        val publicationAudio = corePublicationCoordinator.promoteBeforePublication(
            context = context,
            song = song,
            audio = storedAudio
        )
        val promotion = ManagedDownloadStorage.promoteFinalizedPendingAudio(
            context = context,
            audio = publicationAudio
        ) ?: run {
            NPLogger.w(
                TAG,
                "最终发布音频提升未确认，保留恢复凭据: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return FinalizedDownloadPublicationResult.RECOVERY_REQUIRED
        }
        val finalizedAudio = promotion.audio
        val integrity = verifyFinalizedDownloadedArtifactForPublication(
            context = context,
            song = song,
            audio = finalizedAudio,
            sidecarReferences = sidecarReferences
        )
        if (!integrity.isValid) {
            demoteFinalizedMetadataForIntegrityRecovery(
                context = context,
                song = song,
                audio = finalizedAudio,
                sidecarReferences = sidecarReferences,
                operationId = operationId
            )
            NPLogger.w(
                TAG,
                "最终发布完整性校验未通过，禁止目录和完成态发布: " +
                    "song=${song.name}, operationId=$operationId, issues=${integrity.issues}"
            )
            return FinalizedDownloadPublicationResult.RECOVERY_REQUIRED
        }
        if (!DownloadExecutionRoomStore.isArtifactRecoveryAllowed(
                context, operationId, respectRetryDeadline = false
            ) || admissionTicket != null && !admission.isDownloadAdmissionTicketCurrent(
                context, admissionTicket, stableKey = songKey, operationId = operationId
            )
        ) return FinalizedDownloadPublicationResult.STALE
        return commitFinalizedDownloadPublication(
            context, song, songKey, storedAudio, finalizedAudio, sidecarReferences,
            expectedAttemptId, operationId, expectedArtifactLeaseId, admissionTicket,
            terminalTemporaryWriteTargets, promotion.terminalTemporaryWriteCleanupRecorded
        )
    }

    private suspend fun commitFinalizedDownloadPublication(
        context: Context,
        song: SongItem,
        songKey: String,
        storedAudio: StoredEntry,
        finalizedAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences?,
        expectedAttemptId: Long?,
        operationId: String?,
        expectedArtifactLeaseId: String?,
        admissionTicket: Long?,
        terminalTemporaryWriteTargets: List<String>,
        terminalTemporaryWriteCleanupRecorded: Boolean
    ): FinalizedDownloadPublicationResult {
        // promotion 会让旧 pending 引用立即失效。先把内存桥接切到正式引用，
        // 再发布 artifact 和 catalog，避免首播线程在这个窗口内拿到失效 URI
        audioReferences.rememberCompletedAudioReference(
            song = song,
            storedAudio = finalizedAudio
        )
        val artifactFinalizationResult = runCatching {
            managedDownloadArtifactCoordinator.markFinalized(
                context = context,
                song = song,
                storedAudio = finalizedAudio,
                expectedLeaseId = expectedArtifactLeaseId
            )
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "最终发布写入 artifact 状态失败，保留正式音频等待恢复: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "error=${error.message}",
                error
            )
        }.getOrNull()
        val artifactFinalized = artifactFinalizationResult?.isApplied == true
        if (!artifactFinalized) {
            // promotion 已经把音频移出 pending，不能再让 catalog、task 或 operation
            // 先进入完成态。保留有界播放桥并安排恢复，下一轮会用同一正式引用重试
            completedAudioReferences.releaseCompletedAudioReference(
                songKey = songKey,
                expectedAudio = finalizedAudio,
                retainForPlayback = true
            )
            admission.scheduleStartupArtifactRecovery(context)
            NPLogger.w(
                TAG,
                "最终发布 artifact 未确认，跳过 catalog/task/operation 收口: " +
                    "song=${song.name}, operationId=$operationId, " +
                    "result=$artifactFinalizationResult"
            )
            return FinalizedDownloadPublicationResult.RECOVERY_REQUIRED
        }
        downloadRuntime.publishCompletedDownloadOptimistically(
            context = context,
            song = song,
            storedAudio = finalizedAudio,
            sidecarReferences = sidecarReferences
        )
        // catalog 已经在内存中可见后再清理桥接引用。清理失败时保留短期引用，
        // 由过期回收机制处理，不能为了释放内存重新暴露 pending URI
        completedAudioReferences.releaseCompletedAudioReference(
            songKey = songKey,
            expectedAudio = finalizedAudio,
            // provider 在 promotion 后可能短暂返回 Missing, 保留有界内存桥
            // 让刚完成的歌曲继续使用已校验引用
            retainForPlayback = true
        )
        taskPresentationUpdates.updateTaskStatusImpl(
            songKey,
            DownloadStatus.COMPLETED,
            expectedAttemptId = expectedAttemptId,
            operationId = operationId
        )
        forgetPendingDownloadQueueEntriesForOperation(
            context = context,
            songKey = songKey,
            operationId = operationId
        )
        batchRequests.scheduleCompletedTaskRemoval(
            context = context,
            songKey = songKey,
            expectedAttemptId = expectedAttemptId,
            admissionTicket = admissionTicket
        )
        operationId?.let { id ->
            DownloadExecutionRoomStore.updateState(
                context = context,
                operationId = id,
                state = "FINALIZED"
            )
            audioOperations.clearCoreCommitted(id)
        }
        commitArtifacts.cleanupFinalizedPendingArtifacts(
            context = context,
            pendingAudio = storedAudio,
            finalizedAudio = finalizedAudio,
            operationId = operationId,
            terminalTemporaryWriteTargets = terminalTemporaryWriteTargets,
            terminalTemporaryWriteCleanupRecorded = terminalTemporaryWriteCleanupRecorded
        )
        NPLogger.i(
            TAG,
            "下载完成并已发布: song=${song.name}, songKey=$songKey, operationId=$operationId, " +
                "file=${finalizedAudio.name}, size=${finalizedAudio.sizeBytes}"
        )
        DownloadHosts.sources.modGate?.downloaded(song)
        // publishCompletedDownloadOptimistically 已经写入内存和 Room delta；
        // 正常完成不再为每首歌曲触发一次完整目录扫描。真正需要对账的异常路径
        // 会显式请求 forceRefresh
        return FinalizedDownloadPublicationResult.PUBLISHED
    }
}
