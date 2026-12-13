package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.model.sync.SyncData

interface SyncLocalApplyHost {
    suspend fun applyPlaylists(data: SyncData, expectedMutationVersion: Long): Boolean
    fun applyDeletions(data: SyncData, expectedMutationVersion: Long): Boolean
    suspend fun applyFavorites(data: SyncData, expectedMutationVersion: Long): Boolean
    suspend fun applyHistory(data: SyncData, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean
    suspend fun applyStatistics(data: SyncData)
    suspend fun applyVideoSkipRules(data: SyncData, expectedMutationVersion: Long): Boolean

    /**
     * 落地「不喜欢」名单。
     *
     * 默认空实现而不是抽象方法：这个接口有测试替身与多个调用点，
     * 加抽象方法会让所有既有实现立刻编译失败；给默认实现可以把改动面
     * 收敛到真正关心这份名单的那一个实现上。
     */
    suspend fun applyDislikeEntries(data: SyncData) = Unit
}
