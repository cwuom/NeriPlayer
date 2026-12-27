package moe.ouom.neriplayer.data.sync.host

import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import java.io.File
import moe.ouom.neriplayer.data.local.platform.bilibili.BiliVideoSkipRepositoryProvider
import moe.ouom.neriplayer.platform.bilibili.skip.BiliVideoSkipRepository
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.data.playlist.usage.LocalPlaylistPlaybackStatsRepository
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.stats.insight.TrackMatches
import moe.ouom.neriplayer.data.stats.PlaybackStatsCaptureBarrier
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.heartbeat.HeartbeatDislikeSyncSnapshot
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.runtime.SyncLocalDataApplier
import moe.ouom.neriplayer.data.sync.runtime.SyncLocalDataStore
import moe.ouom.neriplayer.data.sync.sanitize.SyncDataSanitizer
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.sync.policy.SyncCoverUrlProjection
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger

internal class AndroidSyncLocalDataStore(
    private val appContext: Context,
    private val storage: SecureTokenStorage,
    private val playlistRepo: LocalPlaylistRepository = LocalPlaylistRepository.getInstance(appContext),
    private val favoriteRepo: FavoritePlaylistRepository = FavoritePlaylistRepository.getInstance(appContext),
    private val playHistoryRepo: PlayHistoryRepository = PlayHistoryRepository.getInstance(appContext),
    private val playbackStatsRepo: PlaybackStatsRepository = PlaybackStatsRepository.getInstance(appContext),
    private val playlistUsageRepo: PlaylistUsageRepository = PlaylistUsageRepository.getInstance(appContext),
    private val localPlaylistPlaybackStatsRepo: LocalPlaylistPlaybackStatsRepository = LocalPlaylistPlaybackStatsRepository.getInstance(appContext),
    private val biliVideoSkipRepo: BiliVideoSkipRepository = BiliVideoSkipRepositoryProvider.getInstance(appContext),
    private val dislikedSongRepo: DislikedSongRepository = DislikedSongRepository(appContext),
    private val readLocalizedContext: () -> Context = { LanguageManager.applyLanguage(appContext) }
) : SyncLocalDataStore {
    private val datasetStore by lazy { FileSyncPlaybackDatasetStore(File(appContext.cacheDir, "sync-v3/playback-staging")) }
    private val snapshotBuilder = AndroidSyncSnapshotBuilder(
        storage, playlistRepo, favoriteRepo, playHistoryRepo,
        playlistUsageRepo, localPlaylistPlaybackStatsRepo, biliVideoSkipRepo,
        dislikeSnapshotProvider = ::consumePendingDislikeSnapshot
    )
    private val sanitizer = SyncDataSanitizer(AndroidSyncSanitizationHost(appContext))
    private val applier = SyncLocalDataApplier(
        AndroidSyncLocalApplyHost(
            appContext, storage, playlistRepo, favoriteRepo, playHistoryRepo,
            playlistUsageRepo, localPlaylistPlaybackStatsRepo, biliVideoSkipRepo, dislikedSongRepo,
            readLocalizedContext
        )
    )

    /**
     * 名单快照的预读结果。
     *
     * 为什么在锁外先读：[DislikedSongRepository.syncSnapshot] 是挂起函数，
     * 而歌单提交锁的回调 `read: () -> T` 不接受挂起。把唯一会挂起的读取
     * 挪到进锁之前，锁内只做纯内存组装，既不破坏作者的锁语义，名单也保持
     * 与其余快照同一事务边界；读取失败会让本次同步直接失败，不生成空名单快照。
     */
    private var pendingDislikeSnapshot: HeartbeatDislikeSyncSnapshot? = null

    /** 给 [AndroidSyncSnapshotBuilder] 的取数口：锁内同步读预读结果。 */
    internal fun consumePendingDislikeSnapshot(): HeartbeatDislikeSyncSnapshot? =
        pendingDislikeSnapshot.also { pendingDislikeSnapshot = null }

    override suspend fun awaitInitialized(): Boolean {
        val started = System.nanoTime()
        var outcome = "failed"
        try {
            return awaitLocalRepositories().also { ready ->
                outcome = if (ready) "ready" else "not_ready"
            }
        } catch (cancelled: CancellationException) {
            outcome = "cancelled"
            throw cancelled
        } finally {
            NPLogger.i("SyncLocalDataStore", "Sync initialize: ${(System.nanoTime() - started) / 1_000_000L} ms, outcome=$outcome")
        }
    }

    private suspend fun awaitLocalRepositories(): Boolean {
        if (!awaitReadiness("playlists", playlistRepo::awaitInitialized) ||
            !awaitReadiness("favorites", favoriteRepo::awaitInitialized) ||
            !awaitReadiness("playback statistics", playbackStatsRepo::awaitInitialized) ||
            !awaitReadiness("play history", playHistoryRepo::awaitInitialized) ||
            !awaitReadiness("playlist usage", playlistUsageRepo::awaitInitialized) ||
            !awaitReadiness("local playlist statistics", localPlaylistPlaybackStatsRepo::awaitInitialized)
        ) return false
        awaitReadiness("playback journal") {
            PlaybackStatsCaptureBarrier.await(appContext)
            true
        }
        return awaitReadiness("playback pending writes") {
            playbackStatsRepo.flushPendingWrites()
            !playbackStatsRepo.hasPendingWrites()
        }
    }

    private suspend fun awaitReadiness(stage: String, action: suspend () -> Boolean): Boolean = try {
        action().also { ready ->
            if (!ready) NPLogger.w("SyncLocalDataStore", "Sync readiness: stage=$stage, outcome=not_ready")
        }
    } catch (error: Exception) {
        val outcome = if (error is CancellationException) "cancelled" else "failed:${error.javaClass.simpleName}"
        NPLogger.w("SyncLocalDataStore", "Sync readiness: stage=$stage, outcome=$outcome")
        throw error
    }
    override fun mutationVersion(): Long = storage.getSyncMutationVersion()
    override suspend fun isPlaybackCurrent(dataset: SyncDataset): Boolean =
        dataset.capturedPlaybackRevision?.let { playbackStatsRepo.checkCapturedRevision(it) } == true
    override suspend fun snapshot(): SyncDataset {
        SyncCoverUrlProjection.prepare()
        val captureStarted = System.nanoTime()
        val captured = playbackStatsRepo.borrowSyncCapture(datasetStore)
        try {
            logDuration("playback capture", captureStarted)
            // 名单快照在进歌单提交锁之前读取（唯一挂起点），锁内不再有挂起调用
            // 失败必须向上抛：吞掉会生成「名单为空」的快照，合并时按空集覆盖云端，
            // 上传成功后云端名单被清空，本机数据随之丢失。
            readPendingDislikeSnapshot()
            val coreStarted = System.nanoTime()
            val core = playlistRepo.withCommittedSyncSnapshot {
                snapshotBuilder.build(readLocalizedContext(), captured.state.clearedAt)
            }
            val data = SyncSongLyricMergePolicy.converge(sanitizer.sanitize(core))
            // 先登记本机歌词，随后读到的远端同文歌词直接共用，不再各占一份内存
            data.lyricOverrides.forEach(SyncLyricTexts::share)
            logDuration("core snapshot", coreStarted)
            NPLogger.i("SyncLocalDataStore", "Sync local data: ${syncDataSummary(data)}")
            return SyncDataset(data, captured.playback, captured.state.revision)
        } catch (failure: Throwable) {
            try { captured.playback.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    /**
     * 预读名单快照并暂存。
     *
     * 单独成方法是为了把「唯一挂起点」隔离出来：`snapshot()` 方法体内已有
     * try/catch 与多处调用，再内联这行会抬高它的 CRAP；本方法只有一次调用，复杂度为 1。
     */
    private suspend fun readPendingDislikeSnapshot() {
        pendingDislikeSnapshot = dislikedSongRepo.syncSnapshot()
    }

    override suspend fun apply(dataset: SyncDataset, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean =
        applyWithPlaylistCheckpoint(dataset, remoteChanged, expectedMutationVersion) {}

    override suspend fun applyWithPlaylistCheckpoint(
        dataset: SyncDataset,
        remoteChanged: Boolean,
        expectedMutationVersion: Long,
        onPlaylistsApplied: () -> Unit
    ): Boolean {
        val started = System.nanoTime()
        try {
            return applyLocalDataset(dataset, remoteChanged, expectedMutationVersion, onPlaylistsApplied).also { applied ->
                NPLogger.i("SyncLocalDataStore", "Sync apply: applied=$applied, remoteChanged=$remoteChanged, ${syncDataSummary(dataset.data)}")
            }
        } finally {
            logDuration("apply", started)
        }
    }

    private suspend fun applyLocalDataset(
        dataset: SyncDataset,
        remoteChanged: Boolean,
        expectedMutationVersion: Long,
        onPlaylistsApplied: () -> Unit
    ): Boolean {
        if (!awaitInitialized()) return false
        val revision = checkNotNull(dataset.capturedPlaybackRevision) { "Playback snapshot revision is missing" }
        return applier.apply(sanitizer.sanitize(dataset.data), remoteChanged, expectedMutationVersion, onPlaylistsApplied) {
            applyPlayback(dataset, revision)
        }
    }

    private suspend fun applyPlayback(dataset: SyncDataset, revision: Long): Boolean {
        val applied = if (dataset.playbackMatchesCaptured) playbackStatsRepo.checkCapturedRevision(revision)
        else playbackStatsRepo.applySyncSnapshot(dataset.playback, dataset.data.playbackStatsClearedAt, revision)
        if (applied && dataset.playbackOffersMoods) playbackStatsRepo.learnMoods(dataset.playback, TrackMatches.of(dataset.data))
        return applied
    }

    private fun logDuration(stage: String, started: Long) {
        NPLogger.i("SyncLocalDataStore", "Sync $stage: ${(System.nanoTime() - started) / 1_000_000L} ms")
    }
}
