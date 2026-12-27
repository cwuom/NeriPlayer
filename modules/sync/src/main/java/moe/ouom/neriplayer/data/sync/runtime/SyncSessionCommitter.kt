package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetMergeResult
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.model.sync.SyncUploadResolution
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongDetails

/**
 * [recorded] 为 false 表示同步配置已被替换；[applied] 为 false 表示本机没有收到合并结果；
 * [caughtUp] 为 false 表示本机还有新变动，需要后续同步
 */
internal class SyncSessionCommit(val recorded: Boolean, val applied: Boolean, val caughtUp: Boolean)

internal class SyncSessionCommitter(
    private val local: SyncLocalDataStore,
    private val nowMs: () -> Long
) {
    suspend fun <TVersion> commit(
        backend: SyncBackend<TVersion>,
        resolution: SyncUploadResolution<SyncDatasetMergeResult, TVersion>,
        firstSync: Boolean,
        mutationVersion: Long,
        observedAt: Long
    ): SyncSessionCommit {
        val applied = if (local.mutationVersion() == mutationVersion) {
            val merged = resolution.merged
            local.applyWithPlaylistCheckpoint(
                merged.dataset,
                firstSync || resolution.remoteChangedDuringSync,
                mutationVersion
            ) {
                val previous = SyncPlaylistBaseline(checkpoint = backend.playlistCheckpoint())
                backend.savePlaylistCheckpoint(
                    SyncPlaylistBaseline.capture(merged.dataset.data.playlists, merged.syncResult) {
                        SyncSongDetails.record(it.songs, previous.songDetails(it.id))
                    }
                )
            }
        } else {
            false
        }
        val localUnchanged = applied && local.mutationVersion() == mutationVersion
        val completedAt = nowMs()
        if (localUnchanged) {
            backend.saveRemoteVersion(resolution.remoteVersion)
            backend.saveSyncTime(observedAt)
        }
        // 远端交换已完成，新产生的本地数据继续重试，合并检查点仍按应用结果推进
        return SyncSessionCommit(backend.saveCompletedSyncTime(completedAt), applied, caughtUp = localUnchanged)
    }
}
