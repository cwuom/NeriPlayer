package moe.ouom.neriplayer.core.download.bootstrap

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedAudioEntry
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry

internal data class ManagedLibraryRebuildItem(
    val audio: StoredEntry,
    val metadata: DownloadedAudioMetadata?,
    val stableKey: String?,
    val artifactId: String?,
    val logicalTimeMs: Long?
)

private const val TAG = "ManagedLibraryRebuilder"

internal object ManagedLibraryRebuilder {
    fun plan(
        snapshot: DownloadLibrarySnapshot,
        allowIncompleteRootPreview: Boolean = false
    ): List<ManagedLibraryRebuildItem> {
        // 裸 document URI 与 tree URI 可指向同一文档，别名索引每份快照只构建一次
        val isKnownReference: (String) -> Boolean = { reference ->
            reference in snapshot.knownReferences || snapshot.referenceIdentityIndex.resolve(reference) != null
        }
        var pendingPublicationCount = 0
        var unfinalizedCount = 0
        var missingSidecarCount = 0
        var firstSkippedName: String? = null
        val plan = snapshot.audioEntries.mapNotNull { audio ->
            val metadata = metadataForAudioEntry(snapshot, audio)
            if (metadata?.audioPublicationPending == true) {
                pendingPublicationCount++
                firstSkippedName = firstSkippedName ?: audio.name
                return@mapNotNull null
            }
            if (
                !isFinalizedDownloadedAudioEntry(
                    rootEntriesComplete = snapshot.rootEntriesComplete ||
                        allowIncompleteRootPreview,
                    isPendingAudioWrite = audio.isPendingAudioWrite,
                    metadata = metadata
                )
            ) {
                unfinalizedCount++
                firstSkippedName = firstSkippedName ?: audio.name
                return@mapNotNull null
            }
            if (!hasKnownFinalizedSidecars(snapshot, metadata, isKnownReference)) {
                missingSidecarCount++
                firstSkippedName = firstSkippedName ?: audio.name
                return@mapNotNull null
            }
            ManagedLibraryRebuildItem(
                audio = audio,
                metadata = metadata,
                stableKey = metadata?.stableKey?.takeIf(String::isNotBlank),
                artifactId = metadata?.artifactId?.takeIf(String::isNotBlank),
                logicalTimeMs = logicalTimeMs(metadata, audio)
            )
        }
        if (firstSkippedName != null) {
            NPLogger.d(
                TAG,
                "目录中的部分音频不作为已下载歌曲展示: total=${snapshot.audioEntries.size}, shown=${plan.size}, " +
                    "pendingPublication=$pendingPublicationCount, unfinalized=$unfinalizedCount, " +
                    "missingSidecar=$missingSidecarCount, first=$firstSkippedName"
            )
        }
        return plan
    }

    fun logicalTimeMs(
        metadata: DownloadedAudioMetadata?,
        audio: StoredEntry
    ): Long? {
        return metadata?.downloadTimeMs?.takeIf { it > 0L }
            ?: metadata?.createdAtMs?.takeIf { it > 0L }
            ?: metadata?.libraryAddedAtMs?.takeIf { it > 0L }
            ?: audio.lastModifiedMs.takeIf { it > 0L }
    }

    /** 侧载目录完整时，缺失的受要求资源不能继续作为已下载成品展示 */
    private fun hasKnownFinalizedSidecars(
        snapshot: DownloadLibrarySnapshot,
        metadata: DownloadedAudioMetadata?,
        isKnownReference: (String) -> Boolean
    ): Boolean {
        if (metadata == null || !snapshot.sidecarEntriesComplete) {
            return true
        }
        // 旧版成品只保证音频与内联元数据，不要求新下载流程的侧载文件
        if (metadata.metadataEmbeddingState == DownloadedAudioEmbeddingState.LEGACY_V15_FINALIZED) {
            return true
        }
        return hasRequiredReference(
            isKnownReference = isKnownReference,
            reference = metadata.coverPath,
            required = hasText(
                metadata.coverUrl,
                metadata.customCoverUrl,
                metadata.originalCoverUrl
            )
        ) && hasRequiredReference(
            isKnownReference = isKnownReference,
            reference = metadata.lyricPath,
            required = hasText(metadata.matchedLyric, metadata.originalLyric)
        ) && hasRequiredReference(
            isKnownReference = isKnownReference,
            reference = metadata.translatedLyricPath,
            required = hasText(
                metadata.matchedTranslatedLyric,
                metadata.originalTranslatedLyric
            )
        ) && hasRequiredReference(
            isKnownReference = isKnownReference,
            reference = metadata.romanizedLyricPath,
            required = hasText(
                metadata.matchedRomanizedLyric,
                metadata.originalRomanizedLyric
            )
        )
    }

    private fun hasRequiredReference(
        isKnownReference: (String) -> Boolean,
        reference: String?,
        required: Boolean
    ): Boolean {
        val normalizedReference = reference?.trim()?.takeIf(String::isNotBlank)
        if (normalizedReference == null) {
            return !required
        }
        return isKnownReference(normalizedReference)
    }

    private fun hasText(vararg values: String?): Boolean {
        return values.any { value -> !value.isNullOrBlank() }
    }
}
