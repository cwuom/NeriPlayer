package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset

interface SyncLocalDataStore {
    suspend fun awaitInitialized(): Boolean
    fun mutationVersion(): Long
    suspend fun snapshot(): SyncDataset
    suspend fun apply(dataset: SyncDataset, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean

    // 分段提交的存储需在歌单写入成功后立即通知，后续步骤可能失败
    suspend fun applyWithPlaylistCheckpoint(
        dataset: SyncDataset,
        remoteChanged: Boolean,
        expectedMutationVersion: Long,
        onPlaylistsApplied: () -> Unit
    ): Boolean = apply(dataset, remoteChanged, expectedMutationVersion).also { if (it) onPlaylistsApplied() }
}
