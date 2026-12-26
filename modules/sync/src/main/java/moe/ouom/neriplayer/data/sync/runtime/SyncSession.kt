package moe.ouom.neriplayer.data.sync.runtime

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetRemoteSnapshot
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetMergeResult
import moe.ouom.neriplayer.data.sync.merge.dataset.SyncDatasetMerger
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import moe.ouom.neriplayer.data.model.sync.SyncUploadResolution
import moe.ouom.neriplayer.data.sync.SyncCoordinator
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongDetails
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.sync.retry.LocalSyncMutationConflictException
import moe.ouom.neriplayer.data.sync.retry.SyncUploadRetryExecutor
import java.io.IOException

class SyncSession(
    private val local: SyncLocalDataStore,
    merger: SyncDataMerger,
    datasetStore: SyncPlaybackDatasetStore,
    private val noChangeMessage: String,
    private val initialUploadMessage: String,
    private val inProgressError: () -> Exception,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val deferredMessage: String
) {
    private val merger = SyncDatasetMerger(merger, datasetStore)

    // 拉取可能耗时，合并和冲突重试都沿用开始拉取时的目标检查点
    private class Checkpoint(private val backend: SyncBackend<*>) {
        val firstSync = backend.isFirstSync
        val time = backend.lastSyncTime
        val playlists = backend.playlistCheckpoint()
        private var saved = playlists

        fun recordUpload(local: SyncDataset, merged: SyncDatasetMergeResult) = save(
            SyncPlaylistBaseline(checkpoint = saved)
                .beforePublication(local.data.playlists, merged.publication.data.playlists, SyncSongDetails::publishing)
        )

        fun recordPublication(local: SyncDataset, resolution: SyncUploadResolution<SyncDatasetMergeResult, *>) {
            if (!resolution.uploadPerformed) return
            val published = resolution.merged.publication.data.playlists
            save(SyncPlaylistBaseline(checkpoint = saved).afterPublication(local.data.playlists, published, SyncSongDetails::confirm))
        }

        private fun save(checkpoint: String?) {
            backend.savePlaylistCheckpoint(checkpoint ?: return)
            saved = checkpoint
        }
    }

    suspend fun <TVersion> execute(backendFactory: () -> SyncBackend<TVersion>): Result<SyncResult> {
        if (!local.awaitInitialized()) {
            return Result.failure(IllegalStateException("Local playlist initialization failed"))
        }
        if (!SyncCoordinator.tryLock()) return Result.failure(inProgressError())
        try {
            return sync(backendFactory())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return Result.failure(error)
        } finally {
            SyncCoordinator.unlock()
        }
    }

    private suspend fun <TVersion> sync(backend: SyncBackend<TVersion>): Result<SyncResult> {
        val mutationVersion = local.mutationVersion()
        local.snapshot().use { localData ->
            val checkpoint = Checkpoint(backend)
            // 合并检查点只能代表已观察到的远端，拉取之后其他设备的修改必须在下次被视为远端变更
            val observedAt = nowMs()
            val fetched = backend.fetch()
            if (fetched.isFailure) return failure(backend, fetched.exceptionOrNull())
            val remote = fetched.getOrThrow()
            val initialRemoteMissing = remote.dataset == null
            val firstSync = checkpoint.firstSync
            val resolved = resolveUpload(backend, localData, remote, mutationVersion, checkpoint)
            if (resolved.isFailure) return uploadFailure(backend, resolved.exceptionOrNull())
            val resolution = resolved.getOrThrow()
            resolution.merged.dataset.use {
                checkpoint.recordPublication(localData, resolution)
                val committer = SyncSessionCommitter(local, nowMs)
                if (!committer.commit(backend, resolution, firstSync, mutationVersion, observedAt)) {
                    return Result.success(SyncResult(success = false, message = deferredMessage,
                        messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))
                }
                return Result.success(SyncSessionResultPolicy.result(
                    resolution, firstSync, initialRemoteMissing, noChangeMessage, initialUploadMessage
                ))
            }
        }
    }

    private suspend fun <TVersion> resolveUpload(
        backend: SyncBackend<TVersion>,
        localData: SyncDataset,
        remote: SyncDatasetRemoteSnapshot<TVersion>,
        mutationVersion: Long,
        checkpoint: Checkpoint
    ): Result<SyncUploadResolution<SyncDatasetMergeResult, TVersion>> {
        val remoteChanged = backend.remoteChanged(remote.version)
        val acknowledged = !checkpoint.firstSync && !remoteChanged
        return SyncUploadRetryExecutor.execute(
            initialRemote = remote,
            initialVersion = remote.version,
            initialRemoteChangedDuringSync = remoteChanged,
            merge = { snapshot ->
                // 冲突重读可能拿到早已离线编辑、刚刚发布的新版本
                val baseline = SyncPlaylistBaseline(acknowledged && snapshot.version == remote.version, checkpoint.playlists)
                merger.merge(localData, snapshot.dataset, checkpoint.time, baseline)
            },
            hasMeaningfulChange = { snapshot, merged -> merger.changed(snapshot.dataset, merged.publication, snapshot.requiresMigrationUpload) },
            upload = { merged, version ->
                if (local.mutationVersion() != mutationVersion) {
                    Result.failure(LocalSyncMutationConflictException(backend.mutationConflictMessage))
                } else {
                    checkpoint.recordUpload(localData, merged)
                    backend.upload(merged.publication, version)
                }
            },
            refetch = { version -> backend.refetch(version).map { it to it.version } },
            isConflict = backend::isConflict,
            disposeMerged = { it.dataset.close() },
            disposeRemote = { it.dataset?.close() }
        )
    }

    private fun <TVersion> uploadFailure(backend: SyncBackend<TVersion>, error: Throwable?): Result<SyncResult> {
        if (error is LocalSyncMutationConflictException) {
            backend.scheduleFollowUp()
            return Result.success(SyncResult(success = false, message = deferredMessage,
                messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))
        }
        return failure(backend, error)
    }

    private fun <TVersion> failure(backend: SyncBackend<TVersion>, error: Throwable?): Result<SyncResult> {
        if (error is CancellationException) throw error
        val failure = error ?: IOException("Sync failed")
        backend.onFailure(failure)
        return Result.failure(failure)
    }
}
