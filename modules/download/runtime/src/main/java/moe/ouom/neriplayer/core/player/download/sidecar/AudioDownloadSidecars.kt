package moe.ouom.neriplayer.core.player.download.sidecar

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.shouldUseIndexedSidecarLookup
import moe.ouom.neriplayer.core.player.download.AUDIO_DOWNLOAD_TAG
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarStage
import moe.ouom.neriplayer.core.player.download.cover.AudioCachedCoverReference
import moe.ouom.neriplayer.core.player.download.cover.AudioDownloadCoverCoordinator
import moe.ouom.neriplayer.core.player.download.lyrics.AudioDownloadLyricsCoordinator
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey

internal suspend fun <T> observeSidecarStage(
    stage: DownloadedSidecarStage,
    observer: ((DownloadedSidecarStage, Boolean) -> Unit)?,
    block: suspend () -> T
): T {
    runCatching { observer?.invoke(stage, true) }
    return try {
        block()
    } finally {
        runCatching { observer?.invoke(stage, false) }
    }
}

internal class AudioDownloadSidecars(
    private val cancellation: AudioDownloadCancellation,
    private val references: AudioDownloadReferences,
    private val operationRegistry: AudioDownloadOperationRegistry,
    private val completedAudioReferenceRegistry: AudioDownloadReferenceRegistry,
    private val coverCoordinator: Lazy<AudioDownloadCoverCoordinator>
) {
    internal suspend fun downloadSidecars(
        context: Context,
        song: SongItem,
        songKey: String,
        baseName: String,
        storedAudio: ManagedDownloadStorage.StoredEntry,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        requireActiveAttempt: Boolean = true,
        operationId: String? = null,
        stageObserver: ((DownloadedSidecarStage, Boolean) -> Unit)? = null
    ): DownloadedSidecarReferences {
        cancellation.ensureSongDownloadNotCancelled(
            songKey = songKey,
            stage = "sidecar_prepare",
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            operationId = operationId,
            requireActiveAttempt = requireActiveAttempt
        )
        val useSequentialSidecarWrites = ManagedDownloadStorage.usesDocumentTree(context)
        val expectedCover = AudioDownloadTransferPolicy.buildCoverDownloadCandidateUrls(song).isNotEmpty()
        val allowIndexedSidecarLookup = shouldUseIndexedSidecarLookup(
            usesDocumentTree = useSequentialSidecarWrites,
            allowSlowLookup = true
        )
        val references = if (useSequentialSidecarWrites) {
            val lyricReferences = observeSidecarStage(
                stage = DownloadedSidecarStage.LYRICS,
                observer = stageObserver
            ) {
                downloadLyrics(
                    context = context,
                    song = song,
                    songKey = songKey,
                    baseName = baseName,
                    batchSessionId = batchSessionId,
                    attemptId = attemptId,
                    requireActiveAttempt = requireActiveAttempt,
                    operationId = operationId
                )
            }
            val cachedCover = observeSidecarStage(
                stage = DownloadedSidecarStage.COVER,
                observer = stageObserver
            ) {
                coverCoordinator.value.cacheCover(
                    context = context,
                    song = song,
                    songKey = songKey,
                    baseName = baseName,
                    storedAudio = storedAudio,
                    batchSessionId = batchSessionId,
                    attemptId = attemptId,
                    requireActiveAttempt = requireActiveAttempt,
                    allowIndexedLookup = allowIndexedSidecarLookup,
                    operationId = operationId
                )
            }
            combineSidecarReferences(cachedCover, expectedCover, lyricReferences)
        } else {
            coroutineScope {
                val lyricJob = async {
                    observeSidecarStage(
                        stage = DownloadedSidecarStage.LYRICS,
                        observer = stageObserver
                    ) {
                        downloadLyrics(
                            context = context,
                            song = song,
                            songKey = songKey,
                            baseName = baseName,
                            serializeWrites = false,
                            batchSessionId = batchSessionId,
                            attemptId = attemptId,
                            requireActiveAttempt = requireActiveAttempt,
                            operationId = operationId
                        )
                    }
                }
                val coverJob = async {
                    observeSidecarStage(
                        stage = DownloadedSidecarStage.COVER,
                        observer = stageObserver
                    ) {
                        coverCoordinator.value.cacheCover(
                            context = context,
                            song = song,
                            songKey = songKey,
                            baseName = baseName,
                            storedAudio = storedAudio,
                            batchSessionId = batchSessionId,
                            attemptId = attemptId,
                            requireActiveAttempt = requireActiveAttempt,
                            allowIndexedLookup = allowIndexedSidecarLookup,
                            operationId = operationId
                        )
                    }
                }
                val lyricReferences = lyricJob.await()
                val cachedCover = coverJob.await()
                combineSidecarReferences(cachedCover, expectedCover, lyricReferences)
            }
        }
        return AudioDownloadSidecarPolicy.mergeDownloadedSidecarReferences(
            references,
            completedAudioReferenceRegistry.peekPartialSidecarReferences(songKey)
                ?.retainCreatedOnly()
        )
    }

    internal suspend fun downloadLyrics(
        context: Context,
        song: SongItem,
        songKey: String,
        baseName: String,
        serializeWrites: Boolean = true,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        requireActiveAttempt: Boolean = true,
        operationId: String? = null
    ): DownloadedSidecarReferences {
        return AudioDownloadLyricsCoordinator.download(
            context = context,
            song = song,
            songKey = songKey,
            baseName = baseName,
            serializeWrites = serializeWrites,
            batchSessionId = batchSessionId,
            attemptId = attemptId,
            requireActiveAttempt = requireActiveAttempt,
            operationId = operationId,
            ensureNotCancelled = { key, stage, session, attempt, active, operation ->
                cancellation.ensureSongDownloadNotCancelled(
                    songKey = key,
                    stage = stage,
                    batchSessionId = session,
                    attemptId = attempt,
                    operationId = operation,
                    requireActiveAttempt = active
                )
            },
            writeSidecar = { key, stage, session, attempt, active, operation, block ->
                cancellation.withNetworkPolicyMutationPermit(
                    songKey = key,
                    stage = stage,
                    batchSessionId = session,
                    attemptId = attempt,
                    operationId = operation,
                    requireActiveAttempt = active,
                    block = block
                )
            },
            rememberPartial = { key, partialOperationId, partialReferences ->
                references.rememberPartialSidecarReferences(
                    songKey = key,
                    sidecarReferences = partialReferences,
                    operationId = partialOperationId
                )
            }
        )
    }

    internal suspend fun downloadSidecarsForCompletedAudio(
        context: Context,
        song: SongItem,
        storedAudio: ManagedDownloadStorage.StoredEntry,
        operationId: String? = null,
        stageObserver: ((DownloadedSidecarStage, Boolean) -> Unit)? = null
    ): DownloadedSidecarReferences = withContext(Dispatchers.IO) {
        val songKey = song.stableKey()
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val referenceLeaseAcquired = normalizedOperationId?.let { id ->
            operationRegistry.claimReferenceOwnershipForEnrichment(songKey, id)
        } ?: true
        if (!referenceLeaseAcquired) {
            NPLogger.d(
                AUDIO_DOWNLOAD_TAG,
                "sidecar 整理发现歌曲已归属更新代次，跳过旧 operation: " +
                    "song=${song.name}, operationId=$normalizedOperationId"
            )
            throw CancellationException("Stale download operation cannot enrich sidecars")
        }
        try {
            val expectedCover = AudioDownloadTransferPolicy.buildCoverDownloadCandidateUrls(song).isNotEmpty()
            references.clearPartialSidecarReferences(
                songKey = songKey,
                operationId = normalizedOperationId
            )
            val downloadedReferences = runCatching {
                downloadSidecars(
                    context = context,
                    song = song,
                    songKey = songKey,
                    baseName = storedAudio.nameWithoutExtension,
                    storedAudio = storedAudio,
                    requireActiveAttempt = false,
                    operationId = normalizedOperationId,
                    stageObserver = stageObserver
                )
            }.getOrElse { error ->
                if (error is CancellationException) {
                    NPLogger.d(AUDIO_DOWNLOAD_TAG, "后台 sidecar 整理已取消: ${song.name}")
                    throw error
                } else {
                    NPLogger.w(
                        AUDIO_DOWNLOAD_TAG,
                        "后台 sidecar 整理失败: ${song.name} - " +
                            "${error.javaClass.simpleName}: ${error.message}",
                        error
                    )
                }
                DownloadedSidecarReferences(expectedCover = expectedCover)
            }
            val createdReferences = references.consumePartialSidecarReferences(
                songKey = songKey,
                operationId = normalizedOperationId
            )?.retainCreatedOnly()
            AudioDownloadSidecarPolicy.mergeDownloadedSidecarReferences(downloadedReferences, createdReferences)
        } finally {
            normalizedOperationId?.takeIf { referenceLeaseAcquired }?.let { id ->
                operationRegistry.releaseReferenceOwnership(songKey, id)
            }
        }
    }

    internal suspend fun repairCoverForCompletedAudio(
        context: Context,
        song: SongItem,
        storedAudio: ManagedDownloadStorage.StoredEntry
    ): DownloadedSidecarReferences = withContext(Dispatchers.IO) {
        val songKey = song.stableKey()
        references.clearPartialSidecarReferences(songKey)
        val cachedCover = runCatching {
            coverCoordinator.value.cacheCover(
                context = context,
                song = song,
                songKey = songKey,
                baseName = storedAudio.nameWithoutExtension,
                storedAudio = storedAudio,
                requireActiveAttempt = false,
                allowIndexedLookup = true
            )
        }.getOrElse { error ->
            if (error is java.util.concurrent.CancellationException) {
                throw error
            }
            NPLogger.w(AUDIO_DOWNLOAD_TAG, "已下载封面修复请求失败: ${song.name} - ${error.message}")
            null
        }
        val createdReferences = references.consumePartialSidecarReferences(songKey)
            ?.retainCreatedOnly()
        return@withContext AudioDownloadSidecarPolicy.mergeDownloadedSidecarReferences(
            DownloadedSidecarReferences(
                coverReference = cachedCover?.reference,
                createdCover = cachedCover?.created == true
            ),
            createdReferences
        )
    }

    private fun combineSidecarReferences(
        cachedCover: AudioCachedCoverReference?,
        expectedCover: Boolean,
        lyricReferences: DownloadedSidecarReferences
    ): DownloadedSidecarReferences =
        DownloadedSidecarReferences(
            coverReference = cachedCover?.reference,
            createdCover = cachedCover?.created == true,
            expectedCover = expectedCover,
            lyricReference = lyricReferences.lyricReference,
            translatedLyricReference = lyricReferences.translatedLyricReference,
            romanizedLyricReference = lyricReferences.romanizedLyricReference,
            lyricContent = lyricReferences.lyricContent,
            translatedLyricContent = lyricReferences.translatedLyricContent,
            romanizedLyricContent = lyricReferences.romanizedLyricContent,
            expectedLyric = lyricReferences.expectedLyric,
            expectedTranslatedLyric = lyricReferences.expectedTranslatedLyric,
            expectedRomanizedLyric = lyricReferences.expectedRomanizedLyric
        )
}
