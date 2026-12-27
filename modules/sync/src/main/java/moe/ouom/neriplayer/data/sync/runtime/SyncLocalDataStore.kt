package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset

interface SyncLocalDataStore {
    suspend fun awaitInitialized(): Boolean
    fun mutationVersion(): Long
    suspend fun snapshot(): SyncDataset

    // 播放统计单独计数的存储，改动版本不变时统计也可能已经往前走了
    suspend fun isPlaybackCurrent(dataset: SyncDataset): Boolean = true
    suspend fun apply(dataset: SyncDataset, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean

    // 分段提交的存储需在歌单写入成功后立即通知，后续步骤可能失败
    suspend fun applyWithPlaylistCheckpoint(
        dataset: SyncDataset,
        remoteChanged: Boolean,
        expectedMutationVersion: Long,
        onPlaylistsApplied: () -> Unit
    ): Boolean = apply(dataset, remoteChanged, expectedMutationVersion).also { if (it) onPlaylistsApplied() }
}
