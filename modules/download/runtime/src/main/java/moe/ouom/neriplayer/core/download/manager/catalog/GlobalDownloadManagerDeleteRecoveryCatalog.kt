package moe.ouom.neriplayer.core.download.manager.catalog

import android.content.Context
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongDeleteIntent
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadDeleteReferenceIndex
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.data.model.download.DownloadedSong

private suspend fun remainingDeleteRecoverySongs(
    context: Context,
    songs: List<DownloadedSong>,
    intent: DownloadedSongDeleteIntent,
    deletedReferences: Set<String>
): List<DownloadedSong> {
    val deletedIndex = ManagedDownloadDeleteReferenceIndex(deletedReferences)
    val remainingSongs = songs.filterNot { deletedIndex.resolve(it.deletionIdentity()) != null }
    val targetIndex = ManagedDownloadDeleteReferenceIndex(intent.targets.map { it.deletionIdentity })
    val targets = remainingSongs.filter { targetIndex.resolve(it.deletionIdentity()) != null }
    val missing = findConfirmedMissingDownloadedSongs(context, targets).toSet()
    return remainingSongs.filterNot { it in missing }
}

internal suspend fun filterMissingDeleteRecoveryPreview(
    context: Context,
    songs: List<DownloadedSong>
): List<DownloadedSong> {
    val intent = PersistentDownloadedSongDeleteIntentStore.read(context) ?: return songs
    if (intent.rootKey != ManagedDownloadStorage.currentSnapshotCacheKey(context)) return songs
    val remainingSongs = remainingDeleteRecoverySongs(context, songs, intent, emptySet())
    return if (isDeleteRecoveryIntentCurrent(context, intent)) remainingSongs else songs
}

private fun isDeleteRecoveryIntentCurrent(context: Context, intent: DownloadedSongDeleteIntent): Boolean {
    if (intent.rootKey != ManagedDownloadStorage.currentSnapshotCacheKey(context)) return false
    val currentIntent = PersistentDownloadedSongDeleteIntentStore.read(context) ?: return false
    return currentIntent.rootKey == intent.rootKey && currentIntent.requestedAtMs == intent.requestedAtMs
}

internal class DeleteRecoveryCatalog(
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val catalogPublication: DownloadCatalogPublication
) {
    // 清理未决侧载不能阻止已删除音频退出可见列表，恢复记录仍由完整删除事务收尾
    suspend fun publishConfirmedDeleteRecoveryCatalog(
        context: Context,
        intent: DownloadedSongDeleteIntent,
        deletedReferences: Set<String>
    ) {
        if (!isDeleteRecoveryIntentCurrent(context, intent)) return
        val (songs, catalogRevision, metadataRevision) = synchronized(downloadedSongCatalog.mutationLock) {
            Triple(
                downloadedSongCatalog.songs.value,
                downloadedSongCatalog.persistenceRevision(),
                downloadedSongCatalog.metadataRevision()
            )
        }
        val remainingSongs = remainingDeleteRecoverySongs(context, songs, intent, deletedReferences)
        if (remainingSongs.size == songs.size) return
        downloadedSongCatalog.metadataSyncMutex.withLock {
            if (isDeleteRecoveryIntentCurrent(context, intent)) {
                catalogPublication.publishScannedDownloadedSongsIfCurrent(
                    context = context,
                    songs = remainingSongs,
                    scanRootKey = ManagedDownloadStorage.currentSnapshotRootKey(context),
                    expectedCatalogRevision = catalogRevision,
                    expectedMetadataRevision = metadataRevision
                )
            }
        }
    }
}
