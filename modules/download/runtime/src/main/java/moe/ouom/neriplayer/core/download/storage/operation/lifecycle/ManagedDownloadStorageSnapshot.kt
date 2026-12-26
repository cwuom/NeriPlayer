package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import moe.ouom.neriplayer.core.download.ManagedDownloadLyricsRefresh
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadSidecarRefreshThrottle
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.*
import moe.ouom.neriplayer.core.download.storage.operation.rootKeyForResolvedRoot
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories

internal class ManagedDownloadStorageSidecarSnapshot(
    private val sidecarRefreshThrottle: ManagedDownloadSidecarRefreshThrottle,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val snapshotIndex: ManagedDownloadSnapshotIndex,
    private val treeDirectories: ManagedDownloadTreeDirectories,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val lyricsRefresh: ManagedDownloadLyricsRefresh
) {
    internal suspend fun refreshDownloadSidecarSnapshot(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        forceRefresh: Boolean = false
    ): DownloadLibrarySnapshot = refreshDownloadSidecarSnapshotImpl(context, snapshot, forceRefresh)

    /** 现场列一遍封面目录，不碰共享快照，免得和同时进行的整库扫描互相作废；没列全时返回 null */
    internal suspend fun listCoverReferences(context: Context): Set<String>? = withContext(Dispatchers.IO) {
        val covers = treeDirectories.refreshSubdirectoryEntries(
            context = context,
            root = directoryAccess.resolveRootBlocking(context),
            subdirectory = COVER_SUBDIRECTORY
        )
        if (covers.isComplete) covers.entries.mapTo(hashSetOf(), StoredEntry::reference) else null
    }

    internal suspend fun refreshDownloadSidecarSnapshotImpl(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        forceRefresh: Boolean = false
    ): DownloadLibrarySnapshot = withContext(Dispatchers.IO) {
        refreshDownloadSidecarSnapshotBlocking(
            context = context,
            snapshot = snapshot,
            respectThrottle = !forceRefresh
        )
    }

    internal fun refreshDownloadSidecarSnapshotBlocking(
        context: Context,
        snapshot: DownloadLibrarySnapshot,
        respectThrottle: Boolean,
        refreshCovers: Boolean = true
    ): DownloadLibrarySnapshot {
        val captured = snapshotCacheStore.captureSnapshot(
            context = context,
            restorePersisted = false
        )
        val activeSnapshot = captured.snapshot
            ?: return snapshotCacheStore.currentSnapshotOrPartial(context)
        val cacheKey = captured.cacheKey
        fun selectCurrent(candidate: DownloadLibrarySnapshot): DownloadLibrarySnapshot {
            return snapshotCacheStore.selectSnapshotIfUnchanged(
                context = context,
                cacheKey = cacheKey,
                snapshot = candidate,
                expectedRevision = captured.revision
            ).snapshot
        }
        if (
            shouldSkipRedundantForcedSidecarRefresh(
                requestedSnapshot = snapshot,
                activeSnapshot = activeSnapshot,
                respectThrottle = respectThrottle
            )
        ) {
            return selectCurrent(activeSnapshot)
        }
        sidecarRefreshThrottle.withLock {
            val nowMs = System.currentTimeMillis()
            if (
                respectThrottle &&
                    sidecarRefreshThrottle.wasRecentlyRefreshed(cacheKey, nowMs)
            ) {
                return selectCurrent(activeSnapshot)
            }
            val root = directoryAccess.resolveRootBlocking(context)
            if (rootKeyForResolvedRoot(root) != cacheKey) {
                return selectCurrent(activeSnapshot)
            }
            val coverRefresh = if (refreshCovers) {
                val standardCovers = treeDirectories.refreshSubdirectoryEntries(
                    context = context,
                    root = root,
                    subdirectory = COVER_SUBDIRECTORY
                )
                standardCovers
            } else {
                ManagedDownloadTreeDirectories.SubdirectoryEntriesRefresh(
                    entries = activeSnapshot.coverEntriesByName.values.toList(),
                    isComplete = true
                )
            }
            val lyricRefresh = treeDirectories.refreshSubdirectoryEntries(
                context = context,
                root = root,
                subdirectory = LYRIC_SUBDIRECTORY
            )
            if (!coverRefresh.isComplete || !lyricRefresh.isComplete) {
                NPLogger.w(
                    TAG,
                    "下载侧载目录刷新不完整，保留旧索引: " +
                        "coversComplete=${coverRefresh.isComplete}, " +
                        "lyricsComplete=${lyricRefresh.isComplete}"
                )
                // buildDownloadLibrarySnapshot 已经把可用的旧侧载合并进 requested
                // snapshot。返回 activeSnapshot 会把同一轮更新的音频核心条目回退掉，
                // 进而让刚提交的歌曲暂时变白
                return selectCurrent(snapshot)
            }
            sidecarRefreshThrottle.recordRefresh(cacheKey)
            val updatedSnapshot = snapshotIndex.applySidecarRefresh(
                snapshot = activeSnapshot,
                coverEntries = coverRefresh.entries,
                lyricEntries = lyricRefresh.entries
            )
            if (updatedSnapshot !== activeSnapshot) {
                val publication = snapshotCacheStore.publishSnapshotIfUnchanged(
                    context = context,
                    cacheKey = cacheKey,
                    snapshot = updatedSnapshot,
                    expectedRevision = captured.revision
                )
                if (publication.published) {
                    lyricsRefresh.notifyRefresh()
                }
                // 并发 core 提交优先于本轮侧载刷新，调用方必须使用实际生效的快照
                return publication.snapshot
            }
            return selectCurrent(updatedSnapshot)
        }
    }
}
