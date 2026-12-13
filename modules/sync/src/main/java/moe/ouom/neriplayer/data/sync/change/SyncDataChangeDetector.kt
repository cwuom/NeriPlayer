package moe.ouom.neriplayer.data.sync.change

import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.sync.policy.SyncBiliVideoSkipMergePolicy

object SyncDataChangeDetector {
    fun hasDataChanged(remote: SyncData, merged: SyncData): Boolean =
        SyncPlaylistChangeDetector.playlistsChanged(remote, merged) ||
            remote.lyricOverrides != merged.lyricOverrides ||
            SyncPlaylistChangeDetector.favoritesChanged(remote, merged) ||
            SyncHistoryChangeDetector.changed(remote, merged) ||
            !SyncBiliVideoSkipMergePolicy.same(remote.biliVideoSkipRules, merged.biliVideoSkipRules) ||
            SyncStatisticsChangeDetector.playbackChanged(remote, merged) ||
            SyncStatisticsChangeDetector.playlistUsageChanged(remote, merged) ||
            // B1：dislike 条目与墓碑必须参与变化检测，否则合并产生了新条目/新删除时
            // 上传侧误判「无变化」跳过写入，另一台设备永远收不到更新。
            SyncDislikeChangeDetector.changed(remote, merged)
}
