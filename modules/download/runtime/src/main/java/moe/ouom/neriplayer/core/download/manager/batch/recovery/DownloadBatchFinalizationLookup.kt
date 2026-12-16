package moe.ouom.neriplayer.core.download.manager.batch.recovery

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.manager.batch.*
import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogStore
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.facade.STARTUP_INITIAL_SCAN_WAIT_TIMEOUT_MS
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadCoreAudioLookup
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.isRecoveryMetadataOwnedBySong
import moe.ouom.neriplayer.core.download.manager.runtime.resolveStoredAudio
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.SongItem

private fun collectNamedFinalizationCandidates(
    snapshot: DownloadLibrarySnapshot,
    song: SongItem,
    normalizedPreferredReference: String?,
    normalizedPreferredName: String?,
    addCandidate: (StoredEntry?) -> Unit
) {
    normalizedPreferredReference?.let { reference ->
        addCandidate(
            snapshot.audioEntriesByLookupKey[reference]
                ?: snapshot.audioEntries.firstOrNull { entry ->
                    entry.reference == reference ||
                        entry.mediaUri == reference ||
                        entry.localFilePath == reference
                }
                ?: snapshot.pendingAudioEntries.firstOrNull { entry ->
                    entry.reference == reference ||
                        entry.mediaUri == reference ||
                        entry.localFilePath == reference
                }
        )
    }
    val preferredEntries = normalizedPreferredName?.let { name ->
        listOfNotNull(
            snapshot.audioEntries.firstOrNull { entry ->
                listOf(entry.name, entry.logicalName).any { actualName ->
                    matchesFinalizationStoredName(
                        actualName = actualName,
                        expectedName = name
                    )
                }
            },
            snapshot.pendingAudioEntries.firstOrNull { entry ->
                listOf(entry.name, entry.logicalName).any { actualName ->
                    matchesFinalizationStoredName(
                        actualName = actualName,
                        expectedName = name
                    )
                }
            }
        )
    }.orEmpty()
    preferredEntries.forEach(addCandidate)
    addCandidate(ManagedDownloadStorage.findPendingDownloadedAudio(snapshot, song))
    addCandidate(ManagedDownloadStorage.findDownloadedAudio(snapshot, song))
}

internal fun isUsableFinalizationAudioEntry(
    audio: StoredEntry
): Boolean {
    return !audio.isDirectory &&
        (audio.sizeBytes > 0L || !audio.sizeKnown) &&
        ManagedDownloadStorage.resolveStoredEntryPlaybackUri(
            entry = audio,
            allowPending = true
        ) != null
}

internal fun matchesFinalizationCandidateName(
    audio: StoredEntry,
    candidateBaseNames: Collection<String>
): Boolean {
    val actualName = ManagedDownloadTreeNaming.logicalAudioName(audio.name)
        .substringBeforeLast('.', ManagedDownloadTreeNaming.logicalAudioName(audio.name))
        .replace(Regex(" \\(\\d+\\)$"), "")
        .let(ManagedDownloadTreeNaming::canonicalLookupName)
    return candidateBaseNames.any { baseName ->
        ManagedDownloadTreeNaming.canonicalLookupName(
            ManagedDownloadTreeNaming.logicalAudioName(baseName)
        ) == actualName
    }
}

internal fun matchesFinalizationStoredName(
    actualName: String,
    expectedName: String
): Boolean {
    val canonicalActualName = ManagedDownloadTreeNaming.canonicalLookupName(
        ManagedDownloadTreeNaming.logicalAudioName(actualName)
    )
    val canonicalExpectedName = ManagedDownloadTreeNaming.canonicalLookupName(
        ManagedDownloadTreeNaming.logicalAudioName(expectedName)
    )
    return canonicalActualName == canonicalExpectedName ||
        ManagedDownloadTreeNaming.providerNumberedNameOrdinal(
            actualName = canonicalActualName,
            expectedName = canonicalExpectedName
        ) != null
}

internal class DownloadBatchFinalizationLookup(
    private val catalogPublication: DownloadCatalogPublication,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val downloadedSongCatalogStore: DownloadedSongCatalogStore,
    private val scheduling: DownloadScheduling,
    private val downloadCoreAudioLookup: DownloadCoreAudioLookup
) {
    internal suspend fun findPendingAudioForFinalization(
        context: Context,
        song: SongItem,
        operationId: String?,
        preferredAudioName: String?,
        preferredAudioReference: String? = null
    ): StoredEntry? {
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val normalizedPreferredReference = preferredAudioReference
            ?.trim()
            ?.takeIf(String::isNotBlank)
        normalizedPreferredReference?.let { reference ->
            resolveStoredAudio(context, reference)
                ?.takeIf(::isUsableFinalizationAudioEntry)
                ?.let { audio ->
                    val metadata = downloadedAudioMetadataStore.read(context, audio)
                    if (metadata != null &&
                        isRecoveryMetadataOwnedBySong(metadata, song, normalizedOperationId)
                    ) {
                        return audio
                    }
                }
        }
        downloadCoreAudioLookup.resolveCoreRecoveryAudioCandidate(
            context = context,
            song = song,
            operationId = normalizedOperationId,
            allowFormalAudio = true,
            preferredAudioName = preferredAudioName
        )?.let { candidate ->
            return candidate.audio
        }

        val snapshot = scheduling.loadFinalizationRecoverySnapshot(
            context = context,
            forceRefresh = true
        ) ?: return null
        val normalizedPreferredName = preferredAudioName
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val candidates = linkedMapOf<String, StoredEntry>()
        fun addCandidate(audio: StoredEntry?) {
            if (audio == null || audio.reference.isBlank()) {
                return
            }
            candidates.putIfAbsent(audio.reference, audio)
        }

        collectNamedFinalizationCandidates(snapshot, song, normalizedPreferredReference, normalizedPreferredName, ::addCandidate)
        val likelyNames = ManagedDownloadStorage.buildCandidateBaseNames(song).toSet()
        (snapshot.audioEntries + snapshot.audioEntriesWithoutMetadata)
            .asSequence()
            .filter(::isUsableFinalizationAudioEntry)
            .filter { audio ->
                matchesFinalizationCandidateName(
                    audio = audio,
                    candidateBaseNames = likelyNames
                )
            }
            .forEach(::addCandidate)
        var directMetadataProbeBudget = 8
        candidates.values.forEach { audio ->
            val indexedMetadata = metadataForAudioEntry(
                snapshot = snapshot,
                audio = audio
            )
            val metadata = indexedMetadata ?: if (directMetadataProbeBudget > 0) {
                directMetadataProbeBudget--
                runCatching { downloadedAudioMetadataStore.read(context, audio) }.logFallback(TAG) { "批量收尾读取音频元数据失败: file=${audio.name}" }.getOrNull()
            } else {
                null
            }
            if (
                metadata != null &&
                    isRecoveryMetadataOwnedBySong(metadata, song, normalizedOperationId)
            ) {
                return audio
            }
        }

        (snapshot.pendingAudioEntries + snapshot.audioEntries + snapshot.audioEntriesWithoutMetadata)
            .asSequence()
            .filter(::isUsableFinalizationAudioEntry).singleOrNull { audio ->
                matchesFinalizationCandidateName(
                    audio = audio,
                    candidateBaseNames = likelyNames
                )
            }
            ?.let { audio ->
                val metadata = runCatching {
                    downloadedAudioMetadataStore.read(context, audio)
                }.logFallback(TAG) { "批量收尾读取音频元数据失败: file=${audio.name}" }.getOrNull()
                if (
                    metadata != null &&
                        isRecoveryMetadataOwnedBySong(metadata, song, normalizedOperationId)
                ) {
                    return audio
                }
            }
        return null
    }

    internal suspend fun buildBatchDownloadLibrarySnapshot(
        context: Context
    ): DownloadLibrarySnapshot? {
        val refreshedSnapshot = withTimeoutOrNull(
            STARTUP_INITIAL_SCAN_WAIT_TIMEOUT_MS.milliseconds
        ) {
            scheduling.loadFinalizationRecoverySnapshot(
                context = context,
                forceRefresh = true,
                allowFreshCacheReuse = false
            )
        }
        if (refreshedSnapshot == null || !refreshedSnapshot.rootEntriesComplete) {
            NPLogger.w(
                TAG,
                "批量下载未能在启动预算内取得完整目录快照: " +
                    "snapshot=" + (refreshedSnapshot != null)
            )
            catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
        }
        return refreshedSnapshot
    }

    internal fun loadBatchCompletionCatalogIndex(
        context: Context
    ): DownloadedSongCatalogIndex {
        if (downloadedSongCatalog.ready) {
            return downloadedSongCatalog.index
        }
        val restoredSongs = runCatching {
            downloadedSongCatalogStore.restore(context.applicationContext)
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "批量预检读取持久下载目录失败，继续使用当前索引: ${error.message}",
                error
            )
        }.getOrNull()
        return restoredSongs?.let(::buildDownloadedSongCatalogIndex)
            ?: downloadedSongCatalog.index
    }
}
