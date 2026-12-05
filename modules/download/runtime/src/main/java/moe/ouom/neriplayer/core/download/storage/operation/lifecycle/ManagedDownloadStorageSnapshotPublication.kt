package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadLyricsRefresh
import moe.ouom.neriplayer.core.download.SnapshotEntryBucket
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.download.DownloadLibraryEntry
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal class ManagedDownloadStorageSnapshotPublication(
    private val lyricsRefresh: ManagedDownloadLyricsRefresh,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore
) {
    internal fun currentSnapshotCacheKey(context: Context): String {
        return snapshotCacheStore.currentKey(context)
    }

    internal fun ensureSnapshotCacheReady(context: Context): Boolean {
        return snapshotCacheStore.ensureReady(context)
    }

    internal fun cachedDownloadLibrarySnapshot(
        context: Context,
        restorePersisted: Boolean = true
    ): DownloadLibrarySnapshot? {
        return snapshotCacheStore.cachedSnapshot(context, restorePersisted)
    }

    internal fun updateSnapshotCacheAfterStoredEntryWrite(
        context: Context,
        storedEntry: StoredEntry,
        bucket: SnapshotEntryBucket
    ): Boolean {
        return snapshotCacheStore.updateAfterStoredEntryWrite(context, storedEntry, bucket)
            .also {
                if (bucket == SnapshotEntryBucket.LYRIC) {
                    lyricsRefresh.notifyRefresh()
                }
            }
    }

    internal fun updateSnapshotCacheAfterDelete(
        context: Context,
        deletedReferences: Set<String>
    ): Boolean {
        return snapshotCacheStore.updateAfterDelete(context, deletedReferences)
            .also { updated ->
                if (updated && deletedReferences.isNotEmpty()) {
                    lyricsRefresh.notifyRefresh()
                }
            }
    }

    internal fun resolveSnapshotForIndexedLookup(context: Context): DownloadLibrarySnapshot? {
        snapshotCacheStore.peekSnapshot()?.let { return it }
        if (ensureSnapshotCacheReady(context)) {
            snapshotCacheStore.peekSnapshot()?.let { return it }
        }
        return null
    }

    internal fun invalidateSnapshotCache(context: Context? = null) {
        snapshotCacheStore.invalidate(context)
        lyricsRefresh.notifyRefresh()
    }

}

internal fun metadataForAudioEntry(
    snapshot: DownloadLibrarySnapshot?,
    audio: StoredEntry
): DownloadedAudioMetadata? {
    return metadataForAudioEntryImpl(snapshot, audio)
}

internal fun applyMetadataWriteToSnapshot(
    snapshot: DownloadLibrarySnapshot,
    metadataEntry: StoredEntry,
    metadata: DownloadedAudioMetadata
): DownloadLibrarySnapshot {
    return ManagedDownloadSnapshotIndex.applyMetadataWrite(snapshot, metadataEntry, metadata)
}

internal fun applyStoredEntryWriteToSnapshot(
    snapshot: DownloadLibrarySnapshot,
    storedEntry: StoredEntry,
    bucket: SnapshotEntryBucket
): DownloadLibrarySnapshot {
    return ManagedDownloadSnapshotIndex.applyStoredEntryWrite(snapshot, storedEntry, bucket)
}

internal fun applySidecarRefreshToSnapshot(
    snapshot: DownloadLibrarySnapshot,
    coverEntries: List<StoredEntry>,
    lyricEntries: List<StoredEntry>
): DownloadLibrarySnapshot {
    return ManagedDownloadSnapshotIndex.applySidecarRefresh(
        snapshot = snapshot,
        coverEntries = coverEntries,
        lyricEntries = lyricEntries
    )
}

internal fun applyReferenceDeletesToSnapshot(
    snapshot: DownloadLibrarySnapshot,
    references: Set<String>
): DownloadLibrarySnapshot {
    return ManagedDownloadSnapshotIndex.applyReferenceDeletes(snapshot, references)
}

internal fun metadataForAudioEntryImpl(
    snapshot: DownloadLibrarySnapshot?,
    audio: DownloadLibraryEntry
): DownloadedAudioMetadata? {
    val metadataByAudioName = snapshot?.metadataByAudioName ?: return null
    if (audio.isPendingAudioWrite) {
        snapshot.pendingMetadataByAudioName[audio.logicalName]?.let { return it }
        snapshot.pendingMetadataByCanonicalAudioName[
            ManagedDownloadTreeNaming.canonicalLookupName(audio.logicalName)
        ]?.let { return it }
    }
    val canonicalAudioName = ManagedDownloadTreeNaming.canonicalLookupName(audio.name)
    val canonicalLogicalName = ManagedDownloadTreeNaming.canonicalLookupName(audio.logicalName)
    return metadataByAudioName[audio.name]
        ?: metadataByAudioName[audio.logicalName]
        ?: snapshot.metadataByCanonicalAudioName[canonicalAudioName]
        ?: snapshot.metadataByCanonicalAudioName[canonicalLogicalName]
        ?: snapshot.metadataByDeclaredAudioName[canonicalAudioName]
        ?: snapshot.metadataByDeclaredAudioName[canonicalLogicalName]
        ?: snapshot.metadataByStoredReference[audio.reference]
        ?: snapshot.metadataByStoredReference[audio.mediaUri]
        ?: audio.localFilePath?.let(snapshot.metadataByStoredReference::get)
}

internal fun composeSnapshot(
    audioEntries: List<StoredEntry>,
    metadataEntries: List<StoredEntry>,
    metadataByAudioName: Map<String, DownloadedAudioMetadata>,
    coverEntries: List<StoredEntry>,
    lyricEntries: List<StoredEntry>,
    rootEntriesComplete: Boolean = true,
    sidecarEntriesComplete: Boolean = true,
    pendingAudioEntries: List<StoredEntry> = emptyList(),
    pendingMetadataByAudioName: Map<String, DownloadedAudioMetadata> = emptyMap(),
    rootEmptyConfirmationPending: Boolean = false
): DownloadLibrarySnapshot {
    return ManagedDownloadSnapshotIndex.compose(
        audioEntries = audioEntries,
        metadataEntries = metadataEntries,
        metadataByAudioName = metadataByAudioName,
        coverEntries = coverEntries,
        lyricEntries = lyricEntries,
        rootEntriesComplete = rootEntriesComplete,
        rootEmptyConfirmationPending = rootEmptyConfirmationPending,
        sidecarEntriesComplete = sidecarEntriesComplete,
        pendingAudioEntries = pendingAudioEntries,
        pendingMetadataByAudioName = pendingMetadataByAudioName
    )
}
