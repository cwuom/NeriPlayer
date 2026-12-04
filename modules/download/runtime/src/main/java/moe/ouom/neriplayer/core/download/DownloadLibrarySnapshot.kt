package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadDeleteReferenceIndex
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndex
import moe.ouom.neriplayer.core.download.index.ManagedLibraryIndexEntry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.DownloadLibraryEntry
import moe.ouom.neriplayer.data.model.download.DownloadLibrarySnapshot as DownloadLibrarySnapshotView
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.storage.facade.metadataForAudioEntryImpl

data class DownloadLibrarySnapshot(
    override val audioEntries: List<StoredEntry>,
    override val audioEntriesByLookupKey: Map<String, StoredEntry>,
    override val metadataEntriesByAudioName: Map<String, StoredEntry>,
    override val metadataByAudioName: Map<String, DownloadedAudioMetadata>,
    val audioEntriesWithoutMetadata: List<StoredEntry>,
    val audioEntriesByStableKey: Map<String, List<StoredEntry>>,
    val audioEntriesBySongId: Map<Long, List<StoredEntry>>,
    val audioEntriesByMediaUri: Map<String, List<StoredEntry>>,
    val audioEntriesByRemoteTrackKey: Map<String, List<StoredEntry>>,
    override val coverEntriesByName: Map<String, StoredEntry>,
    override val lyricEntriesByName: Map<String, StoredEntry>,
    override val knownReferences: Set<String>,
    /** root 子项查询是否完整，false 时不能把空结果当成目录事实 */
    override val rootEntriesComplete: Boolean = true,
    /** Covers/Lyrics 子项查询是否完整，false 时沿用旧侧载索引 */
    override val sidecarEntriesComplete: Boolean = true,
    /** 已完成核心写入但尚未提升为正式文件名的音频 */
    override val pendingAudioEntries: List<StoredEntry> = emptyList(),
    /** pending metadata 与正式 metadata 同名时, 为 pending 音频保留独立凭据 */
    override val pendingMetadataByAudioName: Map<String, DownloadedAudioMetadata> = emptyMap(),
    /** 本轮根目录已完整返回空，仅等待防瞬时空结果的第二次确认 */
    override val rootEmptyConfirmationPending: Boolean = false
) : DownloadLibrarySnapshotView {
    internal val referenceIdentityIndex by lazy {
        ManagedDownloadDeleteReferenceIndex(buildSet {
            addAll(knownReferences)
            (coverEntriesByName.values + lyricEntriesByName.values).forEach { entry ->
                add(entry.reference)
                add(entry.mediaUri)
            }
        })
    }
    override val metadataEntriesByCanonicalAudioName: Map<String, StoredEntry> by lazy {
        buildMap {
            metadataEntriesByAudioName.forEach { (audioName, entry) ->
                val key = ManagedDownloadTreeNaming.canonicalLookupName(audioName)
                if (key !in this) put(key, entry)
            }
        }
    }
    override val metadataByCanonicalAudioName: Map<String, DownloadedAudioMetadata> by lazy {
        buildMap {
            metadataByAudioName.forEach { (audioName, metadata) ->
                val key = ManagedDownloadTreeNaming.canonicalLookupName(audioName)
                if (key !in this) put(key, metadata)
            }
        }
    }
    override val pendingMetadataByCanonicalAudioName: Map<String, DownloadedAudioMetadata> by lazy {
        buildMap {
            pendingMetadataByAudioName.forEach { (audioName, metadata) ->
                val key = ManagedDownloadTreeNaming.canonicalLookupName(audioName)
                if (key !in this) put(key, metadata)
            }
        }
    }
    override val metadataByDeclaredAudioName: Map<String, DownloadedAudioMetadata> by lazy {
        buildMap {
            metadataByAudioName.values.forEach { metadata ->
                val key = metadata.audioFileName
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                    ?.let(ManagedDownloadTreeNaming::canonicalLookupName)
                    ?: return@forEach
                if (key !in this) put(key, metadata)
            }
        }
    }
    internal val metadataByStoredReference: Map<String, DownloadedAudioMetadata> by lazy {
        buildMap {
            metadataByAudioName.values.forEach { metadata ->
                val reference = metadata.mediaUri
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                    ?: return@forEach
                if (reference !in this) put(reference, metadata)
            }
        }
    }
    internal val artifactOwnerAudioNamesByReference: Map<String, Set<String>> by lazy {
        buildMap<String, MutableSet<String>> {
            metadataByAudioName.forEach { (audioName, metadata) ->
                listOfNotNull(
                    metadata.coverPath,
                    metadata.lyricPath,
                    metadata.translatedLyricPath,
                    metadata.romanizedLyricPath
                ).forEach { reference ->
                    getOrPut(reference) { linkedSetOf() }.add(audioName)
                }
            }
        }
    }
    override fun metadataForAudioEntry(audio: DownloadLibraryEntry): DownloadedAudioMetadata? {
        return ManagedDownloadStorage.metadataForAudioEntryImpl(this, audio)
    }
}

internal enum class SnapshotEntryBucket {
    AUDIO,
    COVER,
    LYRIC
}

internal data class FastIndexReadResult(
    val entries: List<ManagedLibraryIndexEntry>,
    val rootEntries: List<ManagedLibraryFastIndex.RootEntry>
)
