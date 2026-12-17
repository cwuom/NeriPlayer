package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.model.sync.SyncData

class SyncLocalDataApplier(private val host: SyncLocalApplyHost) {
    suspend fun apply(
        data: SyncData,
        remoteChanged: Boolean,
        expectedMutationVersion: Long,
        onPlaylistsApplied: () -> Unit = {},
        applyPlayback: suspend () -> Boolean = { true }
    ): Boolean {
        // 永久恢复记录先落盘，后续容器写入中断也不能失去防回流依据
        if (!host.applyDeletions(data, expectedMutationVersion)) return false
        if (!host.applyPlaylists(data, expectedMutationVersion)) return false
        onPlaylistsApplied()
        if (!host.applyFavorites(data, expectedMutationVersion)) return false
        if (!host.applyHistory(data, remoteChanged, expectedMutationVersion)) return false
        if (!applyPlayback()) return false
        host.applyStatistics(data)
        // 名单放在最后：它不依赖前面任何一步的中间状态，失败也不影响已落盘的数据。
        // 顺序上刻意排在 skip 之后，避免打乱既有各段的调用次序约定
        if (!host.applyVideoSkipRules(data, expectedMutationVersion)) return false
        host.applyDislikeEntries(data)
        return true
    }
}
