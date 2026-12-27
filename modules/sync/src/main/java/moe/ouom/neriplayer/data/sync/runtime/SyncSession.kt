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
    private val deferredMessage: String,
    /** 用户点名要同步的目标，正等着结果：排队等前一个同步结束，本机没跟上时马上再来一轮；后台同步仍直接让出，由任务稍后重试 */
    requestedTargetId: String? = null
) {
    private val requestedByUser = requestedTargetId != null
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
            save(
                SyncPlaylistBaseline(checkpoint = saved)
                    .afterPublication(local.data.playlists, published, resolution.merged.syncResult, SyncSongDetails::confirm)
            )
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
        if (!enter()) return Result.failure(inProgressError())
        try {
            return syncUntilSettled(backendFactory)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return Result.failure(error)
        } finally {
            SyncCoordinator.unlock()
        }
    }

    private suspend fun enter(): Boolean =
        if (requestedByUser) SyncCoordinator.lockWithin(MAX_WAIT_MS) else SyncCoordinator.tryLock()

    private suspend fun <TVersion> syncUntilSettled(backendFactory: () -> SyncBackend<TVersion>): Result<SyncResult> {
        val backend = backendFactory()
        val rounds = SyncRounds(sync(backend))
        try {
            if (requestedByUser) catchUp(rounds, backendFactory)
        } finally {
            // 界面关掉会取消补做，已经写进云端的那一轮仍要有后台来接手
            if (rounds.needsFollowUp) backend.scheduleFollowUp()
        }
        val outcome = rounds.outcome
        return if (outcome.settled || !requestedByUser) outcome.result else outcome.result.map(::awaitingLocal)
    }

    // 放歌时本机一直有新记录，后续同步又可能要等播放结束，自动同步关着时更不会来
    private suspend fun <TVersion> catchUp(rounds: SyncRounds, backendFactory: () -> SyncBackend<TVersion>) {
        repeat(MAX_CATCH_UP_ROUNDS) {
            if (rounds.outcome.settled) return
            val next = syncAgain(backendFactory)
            rounds.add(next)
            if (next.result.isFailure) return
        }
    }

    private suspend fun <TVersion> syncAgain(backendFactory: () -> SyncBackend<TVersion>): SyncRound = try {
        sync(backendFactory())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        SyncRound(Result.failure(error))
    }

    private fun awaitingLocal(result: SyncResult) =
        result.copy(message = deferredMessage, messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING)

    private suspend fun <TVersion> sync(backend: SyncBackend<TVersion>): SyncRound {
        SyncLocalCapture.of(local).use { capture ->
            val checkpoint = Checkpoint(backend)
            // 合并检查点只能代表已观察到的远端，拉取之后其他设备的修改必须在下次被视为远端变更
            val observedAt = nowMs()
            val fetched = backend.fetch()
            if (fetched.isFailure) return SyncRound(failure(backend, fetched.exceptionOrNull()))
            val remote = fetched.getOrThrow()
            val initialRemoteMissing = remote.dataset == null
            val firstSync = checkpoint.firstSync
            val resolved = resolveUpload(backend, capture, remote, checkpoint)
            if (resolved.isFailure) return uploadFailure(backend, resolved.exceptionOrNull())
            val resolution = resolved.getOrThrow()
            val outcome = Result.success(SyncSessionResultPolicy.result(
                resolution, firstSync, initialRemoteMissing, noChangeMessage, initialUploadMessage
            ))
            return resolution.merged.dataset.use {
                keepingPublished(outcome, resolution.uploadPerformed) {
                    checkpoint.recordPublication(capture.dataset, resolution)
                    val commit = SyncSessionCommitter(local, nowMs)
                        .commit(backend, resolution, firstSync, capture.mutationVersion, observedAt)
                    if (!commit.recorded) SyncRound(deferred(), needsFollowUp = !commit.caughtUp)
                    else SyncRound(outcome, published = resolution.uploadPerformed, settled = commit.applied, needsFollowUp = !commit.caughtUp)
                }
            }
        }
    }

    // 云端已经写好，写回本机出的错由下一轮重做；没有下一轮的后台同步照旧报错，由任务重试
    private suspend fun keepingPublished(outcome: Result<SyncResult>, uploaded: Boolean, commit: suspend () -> SyncRound): SyncRound = try {
        commit()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (!requestedByUser || !uploaded) throw error
        SyncRound(outcome, published = true, settled = false, needsFollowUp = true)
    }

    private suspend fun <TVersion> resolveUpload(
        backend: SyncBackend<TVersion>,
        capture: SyncLocalCapture,
        remote: SyncDatasetRemoteSnapshot<TVersion>,
        checkpoint: Checkpoint
    ): Result<SyncUploadResolution<SyncDatasetMergeResult, TVersion>> {
        val remoteChanged = backend.remoteChanged(remote.version)
        val acknowledged = !checkpoint.firstSync && !remoteChanged
        var migrating = remote.requiresMigrationUpload
        return SyncUploadRetryExecutor.execute(
            initialRemote = remote,
            initialVersion = remote.version,
            initialRemoteChangedDuringSync = remoteChanged,
            merge = { snapshot ->
                migrating = snapshot.requiresMigrationUpload
                // 读完整份旧归档可能要几分钟，放歌时本机每隔十几秒就有新记录，合并前换成最新的一份
                if (requestedByUser || migrating) capture.refresh()
                // 冲突重读可能拿到早已离线编辑、刚刚发布的新版本
                val baseline = SyncPlaylistBaseline(acknowledged && snapshot.version == remote.version, checkpoint.playlists)
                merger.merge(capture.dataset, snapshot.dataset, checkpoint.time, baseline)
            },
            hasMeaningfulChange = { snapshot, merged -> merger.changed(snapshot.dataset, merged.publication, snapshot.requiresMigrationUpload) },
            upload = { merged, version ->
                // 确认过的升级不能一直等不到安静的时刻，新的播放记录留给下一轮。
                // 歌单和删除记录变了仍要重来：刚撤销的删除一旦发布，云端独有的歌就找不回来
                if (capture.isCurrent || migrating && capture.onlyPlaybackChanged()) {
                    checkpoint.recordUpload(capture.dataset, merged)
                    backend.upload(merged.publication, version)
                } else {
                    Result.failure(LocalSyncMutationConflictException(backend.mutationConflictMessage))
                }
            },
            refetch = { version -> backend.refetch(version).map { it to it.version } },
            isConflict = backend::isConflict,
            disposeMerged = { it.dataset.close() },
            disposeRemote = { it.dataset?.close() }
        )
    }

    private fun <TVersion> uploadFailure(backend: SyncBackend<TVersion>, error: Throwable?): SyncRound {
        if (error is LocalSyncMutationConflictException) {
            return SyncRound(deferred(), settled = false, needsFollowUp = true)
        }
        return SyncRound(failure(backend, error))
    }

    private fun deferred(): Result<SyncResult> = Result.success(SyncResult(success = false, message = deferredMessage,
        messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))

    private fun <TVersion> failure(backend: SyncBackend<TVersion>, error: Throwable?): Result<SyncResult> {
        if (error is CancellationException) throw error
        val failure = error ?: IOException("Sync failed")
        backend.onFailure(failure)
        return Result.failure(failure)
    }

    private companion object {
        /** 等得太久就报告正在同步，不能让用户一直困在确认弹窗里 */
        const val MAX_WAIT_MS = 120_000L
        const val MAX_CATCH_UP_ROUNDS = 2
    }
}
