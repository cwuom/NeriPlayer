package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetMergeResult
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.model.sync.SyncUploadResolution
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongDetails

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
    ): Boolean {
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
        } else {
            backend.scheduleFollowUp()
        }
        // 远端交换已完成，新产生的本地数据继续重试，合并检查点仍按应用结果推进
        return backend.saveCompletedSyncTime(completedAt)
    }
}
