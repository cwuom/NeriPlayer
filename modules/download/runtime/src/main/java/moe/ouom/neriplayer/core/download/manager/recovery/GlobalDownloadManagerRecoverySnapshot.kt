package moe.ouom.neriplayer.core.download.manager.recovery

import android.content.Context
import java.util.Locale
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.CoreRecoveryAudioCandidate
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.manager.batch.recovery.isUsableFinalizationAudioEntry
import moe.ouom.neriplayer.core.download.manager.batch.recovery.matchesFinalizationCandidateName
import moe.ouom.neriplayer.core.download.manager.batch.recovery.matchesFinalizationStoredName
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.isRecoveryMetadataOwnedBySong
import moe.ouom.neriplayer.core.download.manager.runtime.resolveStoredAudio
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.policy.commit.isDurableCoreArtifactState
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

private fun addFormalCoreRecoveryCandidates(
    snapshot: DownloadLibrarySnapshot?,
    song: SongItem,
    normalizedOperationId: String?,
    matchesCoreRecoveryCandidateName: (StoredEntry) -> Boolean,
    addCandidate: (StoredEntry) -> Unit
) {
    snapshot?.let { currentSnapshot ->
        (currentSnapshot.audioEntries + currentSnapshot.audioEntriesWithoutMetadata)
            .asSequence()
            .filter(::isUsableFinalizationAudioEntry)
            .filter(matchesCoreRecoveryCandidateName)
            .forEach(addCandidate)
    }
    // 旧版本可能只保留 metadata 的 audioFileName 或 SAF 引用，
    // 不能把文件名模板差异当成音频不存在
    snapshot?.let { currentSnapshot ->
        currentSnapshot.audioEntries
            .asSequence()
            .filter(::isUsableFinalizationAudioEntry)
            .filter { audio ->
                val metadata = metadataForAudioEntry(
                    snapshot = currentSnapshot,
                    audio = audio
                ) ?: return@filter false
                isRecoveryMetadataOwnedBySong(metadata, song, normalizedOperationId)
            }
            .forEach(addCandidate)
    }
}

private fun selectBestCoreRecoveryMatch(
    matches: List<CoreRecoveryAudioCandidate>
): CoreRecoveryAudioCandidate? {
    return matches
        .distinctBy { candidate ->
            candidate.audio.reference to candidate.metadata
        }
        .sortedWith(
            compareByDescending<CoreRecoveryAudioCandidate> {
                it.operationMatches
            }
                .thenByDescending { it.identityMatches }
                .thenByDescending { it.audio.isPendingAudioWrite }
                .thenByDescending { it.metadata?.downloadFinalized == true }
                .thenByDescending { it.audio.lastModifiedMs }
                .thenByDescending { it.audio.sizeBytes }
        )
        .firstOrNull()
}

private suspend fun addPendingRecoveryCandidates(context: Context, addCandidate: (StoredEntry) -> Unit) {
    runCatching {
        ManagedDownloadStorage.listPendingAudioWrites(
            context = context,
            forceRefresh = true
        )
    }.logFallback("GlobalDownloadManager") { "恢复下载时枚举 pending 音频失败" }.getOrNull()?.forEach(addCandidate)
}

private class CoreMetadataProbeBudget(var remaining: Int = 8)

internal class DownloadCoreAudioLookup(
    private val downloadRuntime: DownloadRuntime,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val scheduling: DownloadScheduling,
    private val completedAudioReferences: AudioDownloadReferenceRegistry,
    private val downloadInvalidCoreRecovery: DownloadInvalidCoreRecovery
) {
    internal suspend fun resolveCoreRecoveryAudioCandidate(
        context: Context,
        song: SongItem,
        operationId: String?,
        forceRefreshSnapshot: Boolean = false,
        allowFormalAudio: Boolean = false,
        preferredAudioName: String? = null
    ): CoreRecoveryAudioCandidate? {
        val normalizedOperationId = operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val cachedSnapshot = if (forceRefreshSnapshot) {
            null
        } else {
            ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
                context = context,
                restorePersisted = false
            )
        }
        val snapshot = cachedSnapshot ?: scheduling.loadFinalizationRecoverySnapshot(
            context = context,
            forceRefresh = true
        )

        val candidates = linkedMapOf<String, StoredEntry>()
        collectInitialCoreRecoveryAudio(context, song, snapshot, preferredAudioName, candidates)
        fun addCandidate(audio: StoredEntry?) {
            if (audio == null || audio.reference.isBlank()) return
            candidates.putIfAbsent(audio.reference, audio)
        }
        val coreRecoveryCandidateBaseNames =
            ManagedDownloadStorage.buildCandidateBaseNames(song).toSet()
        fun matchesCoreRecoveryCandidateName(
            audio: StoredEntry
        ): Boolean {
            return matchesFinalizationCandidateName(
                audio = audio,
                candidateBaseNames = coreRecoveryCandidateBaseNames
            )
        }
        if (allowFormalAudio) {
            addFormalCoreRecoveryCandidates(
                snapshot, song, normalizedOperationId, ::matchesCoreRecoveryCandidateName, ::addCandidate
            )
        }
        val probeBudget = CoreMetadataProbeBudget()
        suspend fun collectMatches(): List<CoreRecoveryAudioCandidate> =
            collectCoreRecoveryMatches(
                context, song, candidates.values, normalizedOperationId, allowFormalAudio
            ) { audio ->
                metadataCandidates(context, audio, snapshot, ::matchesCoreRecoveryCandidateName, probeBudget)
            }

        val bestMatch = selectBestCoreRecoveryMatch(collectMatches())
        if (bestMatch != null) return bestMatch

        // 快照索引若因旧版本或 provider 延迟漏掉了目标，才扩展到全部 pending
        // 候选。正常取消路径不会为每首歌重复读取整棵目录
        if (cachedSnapshot != null) {
            return resolveCoreRecoveryAudioCandidate(
                context = context,
                song = song,
                operationId = operationId,
                forceRefreshSnapshot = true,
                allowFormalAudio = allowFormalAudio,
                preferredAudioName = preferredAudioName
            )
        }
        snapshot?.pendingAudioEntries?.forEach(::addCandidate)
        if (snapshot == null) {
            addPendingRecoveryCandidates(context, ::addCandidate)
        }
        probeBudget.remaining = 8
        selectBestCoreRecoveryMatch(collectMatches())?.let { return it }
        if (allowFormalAudio) {
            // seed metadata 也可能因旧版本或 Provider 瞬时失败完全缺失。
            // 已知 operation 已越过 core 边界时，只接受当前歌曲命名匹配的
            // 音频，先补写 core metadata，再走同一提升器
            val metadataLessCandidates = candidates.values
                .asSequence()
                .filter(::matchesCoreRecoveryCandidateName)
                .filter(::isUsableFinalizationAudioEntry)
                .distinctBy(StoredEntry::reference)
                .toList()
            val metadataLessAudio = metadataLessCandidates
                .singleOrNull()
            if (metadataLessAudio != null &&
                downloadedAudioMetadataStore.read(context, metadataLessAudio) == null &&
                snapshot?.let {
                    metadataForAudioEntry(it, metadataLessAudio)
                } == null
            ) {
                return CoreRecoveryAudioCandidate(
                    audio = metadataLessAudio,
                    metadata = null,
                    operationMatches = false,
                    identityMatches = true
                )
            }
        }
        return null
    }

    private suspend fun collectInitialCoreRecoveryAudio(
        context: Context,
        song: SongItem,
        snapshot: DownloadLibrarySnapshot?,
        preferredAudioName: String?,
        candidates: MutableMap<String, StoredEntry>
    ) {
        fun addCandidate(audio: StoredEntry?) {
            if (audio == null || audio.reference.isBlank()) return
            candidates.putIfAbsent(audio.reference, audio)
        }

        addCandidate(completedAudioReferences.peekCompletedAudioReference(song))
        runCatching { downloadRuntime.resolveStoredAudio(context, song) }.logFallback("GlobalDownloadManager") { "恢复下载时查找已有音频失败: song=${song.name}" }
            .getOrNull()
            ?.let(::addCandidate)
        downloadedSongCatalog.index.find(song)?.let { catalogSong ->
            listOfNotNull(
                catalogSong.mediaUri,
                catalogSong.filePath
            ).forEach { reference ->
                runCatching { resolveStoredAudio(context, reference) }.logFallback("GlobalDownloadManager") { "恢复下载时解析音频引用失败: $reference" }
                    .getOrNull()
                    ?.let(::addCandidate)
            }
        }
        snapshot?.let { currentSnapshot ->
            val pending = ManagedDownloadStorage.findPendingDownloadedAudio(
                currentSnapshot,
                song
            )
            addCandidate(pending)
            addCandidate(ManagedDownloadStorage.findDownloadedAudio(currentSnapshot, song))
            preferredAudioName
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?.let { expectedName ->
                    (currentSnapshot.audioEntries +
                        currentSnapshot.audioEntriesWithoutMetadata +
                        currentSnapshot.pendingAudioEntries)
                        .asSequence()
                        .filter(::isUsableFinalizationAudioEntry)
                        .filter { audio ->
                            listOf(audio.name, audio.logicalName).any { actualName ->
                                matchesFinalizationStoredName(
                                    actualName = actualName,
                                    expectedName = expectedName
                                )
                            }
                        }
                        .forEach(::addCandidate)
                }
        }
        if (snapshot == null) {
            addPendingRecoveryCandidates(context, addCandidate = ::addCandidate)
            runCatching {
                ManagedDownloadStorage.findDownloadedAudio(
                    context = context,
                    song = song,
                    forceRefresh = true
                )
            }.logFallback("GlobalDownloadManager") { "恢复下载时扫描目录查找音频失败: song=${song.name}" }.getOrNull()?.let(::addCandidate)
        }
    }

    private suspend fun metadataCandidates(
        context: Context,
        audio: StoredEntry,
        snapshot: DownloadLibrarySnapshot?,
        matchesCoreRecoveryCandidateName: (StoredEntry) -> Boolean,
        probeBudget: CoreMetadataProbeBudget
    ): List<DownloadedAudioMetadata> {
        val indexed = listOfNotNull(
            snapshot?.let { currentSnapshot ->
                metadataForAudioEntry(
                    snapshot = currentSnapshot,
                    audio = audio
                )
            }
        )
        // 快照已有解析结果时不再为每个 pending 重复读 SAF；只有少量无索引
        // 候选允许直接探测，避免取消风暴把 Provider 读放大成新的卡顿
        val likelyCandidate = matchesCoreRecoveryCandidateName(audio)
        val direct = if (
            indexed.isEmpty() &&
                (likelyCandidate || probeBudget.remaining > 0)
        ) {
            if (!likelyCandidate) probeBudget.remaining--
            runCatching {
                downloadedAudioMetadataStore.read(context, audio)
            }.logFallback("GlobalDownloadManager") { "恢复下载时读取音频元数据失败: file=${audio.name}" }.getOrNull()
        } else {
            null
        }
        return (indexed + listOfNotNull(direct))
            .distinct()
            .filter { metadata ->
                metadata.downloadFinalized == true ||
                    isDurableCoreArtifactState(
                        metadata.artifactState
                            ?.trim()
                            ?.uppercase(Locale.ROOT)
                    )
            }
    }

    private suspend fun collectCoreRecoveryMatches(
        context: Context,
        song: SongItem,
        candidates: Collection<StoredEntry>,
        normalizedOperationId: String?,
        allowFormalAudio: Boolean,
        metadataCandidates: suspend (StoredEntry) -> List<DownloadedAudioMetadata>
    ): List<CoreRecoveryAudioCandidate> {
        val matches = mutableListOf<CoreRecoveryAudioCandidate>()
        candidates.forEach { audio ->
            metadataCandidates(audio).forEach { metadata ->
                val metadataOperationId = metadata.operationId
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                val operationMatches = normalizedOperationId != null &&
                    metadataOperationId == normalizedOperationId
                val identityMatches = isRecoveryMetadataOwnedBySong(
                    metadata, song, normalizedOperationId
                )
                if (
                    identityMatches &&
                        (audio.isPendingAudioWrite || operationMatches || allowFormalAudio) &&
                        downloadInvalidCoreRecovery.invalidCoreAudioReason(context, song, audio, normalizedOperationId.orEmpty()) == null
                ) {
                    matches += CoreRecoveryAudioCandidate(
                        audio = audio,
                        metadata = metadata,
                        operationMatches = operationMatches,
                        identityMatches = identityMatches
                    )
                }
            }
        }
        return matches
    }
}
