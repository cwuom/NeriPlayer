package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import moe.ouom.neriplayer.core.download.ManagedDownloadLyricsRefresh
import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.ManagedDownloadSnapshotWarmup
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageFastIndex
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore

internal class ManagedDownloadStorageSnapshotWarmup(
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val snapshotWarmup: ManagedDownloadSnapshotWarmup,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val fastIndex: ManagedDownloadStorageFastIndex,
    private val sidecarSnapshot: ManagedDownloadStorageSidecarSnapshot,
    private val snapshotBuilder: ManagedDownloadStorageSnapshotBuilder,
    private val lyricsRefresh: ManagedDownloadLyricsRefresh
) {
    internal fun scheduleSnapshotWarmup(
        context: Context,
        refreshSidecars: Boolean = false
    ) {
        val appContext = context.applicationContext
        val cacheKey = snapshotCacheStore.currentKey(appContext)
        snapshotWarmup.schedule(cacheKey, refreshSidecars) {
            runCatching {
                // 即使已有持久化索引, 也先验证 SAF 授权, 防止权限失效后继续展示旧目录
                directoryAccess.resolveRootBlocking(appContext)
                val cachedBeforeBuild = snapshotCacheStore.cachedSnapshot(
                    context = appContext,
                    restorePersisted = false
                )
                val snapshot = if (cachedBeforeBuild == null) {
                    fastIndex.restoreFastIndexPreviewBlocking(appContext)
                    snapshotBuilder.buildDownloadLibrarySnapshotBlocking(
                        context = appContext,
                        forceRefresh = true
                    )
                } else {
                    cachedBeforeBuild
                }
                val shouldRefreshSidecars = snapshotWarmup.shouldRefreshSidecars()
                if (shouldRefreshSidecars) {
                    sidecarSnapshot.refreshDownloadSidecarSnapshotBlocking(
                        context = appContext,
                        snapshot = snapshot,
                        respectThrottle = true,
                        refreshCovers = false
                    )
                } else if (cachedBeforeBuild == null) {
                    lyricsRefresh.notifyRefresh()
                }
            }.onFailure { error ->
                NPLogger.w(TAG, "后台预热下载歌词索引失败: ${error.javaClass.simpleName}")
            }
        }
    }
}
