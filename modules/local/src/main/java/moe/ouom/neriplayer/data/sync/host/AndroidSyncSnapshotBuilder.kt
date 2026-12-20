package moe.ouom.neriplayer.data.sync.host

import android.content.Context
import android.os.Build
import moe.ouom.neriplayer.platform.bilibili.skip.BiliVideoSkipRepository
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.data.playlist.usage.LocalPlaylistPlaybackStatsRepository
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.mapping.fromFavoritePlaylist
import moe.ouom.neriplayer.data.sync.mapping.buildPlaylistSyncSnapshots
import moe.ouom.neriplayer.data.sync.mapping.buildRecentPlaySyncSnapshots
import moe.ouom.neriplayer.data.sync.mapping.toSyncBiliVideoSkipRule
import moe.ouom.neriplayer.data.sync.policy.SyncBiliVideoSkipMergePolicy
import moe.ouom.neriplayer.data.sync.policy.copyWithNormalizedMembershipTokens
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.heartbeat.HeartbeatDislikeSyncSnapshot

internal class AndroidSyncSnapshotBuilder(
    private val storage: SecureTokenStorage,
    private val playlistRepo: LocalPlaylistRepository,
    private val favoriteRepo: FavoritePlaylistRepository,
    private val playHistoryRepo: PlayHistoryRepository,
    private val playlistUsageRepo: PlaylistUsageRepository,
    private val localPlaylistPlaybackStatsRepo: LocalPlaylistPlaybackStatsRepository,
    private val biliVideoSkipRepo: BiliVideoSkipRepository,
    /**
     * 名单快照。
     *
     * 默认空是为了让既有测试按旧签名构造本类不被破坏；真实链路由
     * [AndroidSyncLocalDataStore] 在进歌单提交锁之前预读名单并传入取数函数。
     */
    private val dislikeSnapshotProvider: () -> HeartbeatDislikeSyncSnapshot? = { null },
) {
    fun build(localizedContext: Context, playbackStatsClearedAt: Long): SyncData {
        val deviceId = getDeviceId()
        val syncPlaylists = buildPlaylistSyncSnapshots(playlistRepo.playlists.value, storage.getDeletedPlaylistTimestamps(), localizedContext)
        val syncFavoritePlaylists = favoritePlaylists(localizedContext)

        val syncRecentPlays = buildRecentPlaySyncSnapshots(playHistoryRepo.syncSnapshot(), { deviceId }, localizedContext)
        val syncRecentPlayDeletions = recentPlayDeletions()
        val syncPlaylistSongDeletions = playlistSongDeletions()
        val (syncPlaylistUsageStats, syncPlaylistUsageDeletions) = playlistUsageRepo.syncStatsAndDeletions()
        val localPlaylistPlaybackSnapshot = localPlaylistPlaybackStatsRepo.syncSnapshot()
        val syncBiliVideoSkipRules = videoSkipRules()
        // 没有注入名单仓库（老测试路径）时视为空名单，不触发任何读取
        val syncDislikeSnapshot = dislikeSnapshotProvider.invoke()
        // 解构在 build 外层完成，避免两处 `?.…orEmpty()` 抬高本方法复杂度
        val (dislikeEntries, dislikeDeletions) = dislikeSections(syncDislikeSnapshot)

        // 账本会随每次导入和应用增长，定期整理放在同步前，快照和归档都只处理整理后的内容
        storage.compactLegacyLyrics()
        val data = SyncData(
            deviceId = deviceId,
            deviceName = getDeviceName(),
            lastModified = System.currentTimeMillis(),
            playlists = syncPlaylists,
            favoritePlaylists = syncFavoritePlaylists,
            recentPlays = syncRecentPlays,
            syncLog = emptyList(),
            recentPlayDeletions = syncRecentPlayDeletions,
            playbackStatsClearedAt = playbackStatsClearedAt,
            playlistSongDeletions = syncPlaylistSongDeletions,
            playlistUsageStats = syncPlaylistUsageStats,
            playlistUsageDeletions = syncPlaylistUsageDeletions,
            localPlaylistPlaybackStats = localPlaylistPlaybackSnapshot.stats,
            localPlaylistPlaybackBuckets = localPlaylistPlaybackSnapshot.buckets,
            biliVideoSkipRules = syncBiliVideoSkipRules,
            lyricOverrides = storage.getLyricOverrides() + storage.getLegacyLyricCandidates(),
            dislikeEntries = dislikeEntries,
            dislikeDeletions = dislikeDeletions,
        )
        return SyncSongLyricMergePolicy.prepareLegacy(data)
    }

    /**
     * 取出名单的两个集合。
     *
     * 单独成方法而不是写在 [build] 里，是为了把这段逻辑的复杂度隔离出来；
     * 但本方法自己也不能用 `?.…orEmpty()` 串联——每个安全调用都是一处分支，
     * 两个安全调用加一个 Pair 构造会让 CRAP 直接越过阈值（实测 17.8 > 9）。
     * 改成先判空再分别取字段，分支只剩 1 处。
     */
    private fun dislikeSections(
        snapshot: HeartbeatDislikeSyncSnapshot?,
    ): Pair<List<SyncDislikeEntry>, List<SyncDislikeDeletion>> {
        if (snapshot == null) return emptyList<SyncDislikeEntry>() to emptyList()
        return snapshot.entries to snapshot.deletions
    }
    private fun recentPlayDeletions(): List<moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion> {
        val syncRecentPlayDeletions = storage.getRecentPlayDeletions()
            .map {
                it.copy(mediaUri = LocalSongSupport.sanitizeMediaUriForSync(it.mediaUri))
            }
        return syncRecentPlayDeletions
    }

    private fun playlistSongDeletions(): List<moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion> {
        val syncPlaylistSongDeletions = storage.getPlaylistSongDeletions()
            .map {
                it.copyWithNormalizedMembershipTokens(
                    mediaUri = LocalSongSupport.sanitizeMediaUriForSync(it.mediaUri)
                )
            }

        return syncPlaylistSongDeletions
    }

    private fun favoritePlaylists(localizedContext: Context): List<SyncFavoritePlaylist> {
        val syncFavoritePlaylists = favoriteRepo.getSyncSnapshots().map {
            SyncFavoritePlaylist.fromFavoritePlaylist(it, localizedContext)
        }

        return syncFavoritePlaylists
    }

    private fun videoSkipRules(): List<moe.ouom.neriplayer.data.model.sync.SyncBiliVideoSkipRule> {
        val syncBiliVideoSkipRules = SyncBiliVideoSkipMergePolicy.sanitize(
            biliVideoSkipRepo.snapshot().map { rule -> rule.toSyncBiliVideoSkipRule() }
        )

        return syncBiliVideoSkipRules
    }

    private fun getDeviceId(): String {
        return storage.getOrCreateDeviceId()
    }

    private fun getDeviceName(): String {
        return try {
            "${Build.MANUFACTURER} ${Build.MODEL}"
        } catch (_: Exception) {
            "Unknown Device"
        }
    }
}
