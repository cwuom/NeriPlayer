package moe.ouom.neriplayer.core.player.prepare

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.insight.LocalInsightAnalysis
import moe.ouom.neriplayer.core.player.insight.trackInsightPreferences
import moe.ouom.neriplayer.core.player.lyrics.align.ALIGNER_REVISION
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.core.player.prefetch.isOnMobileData
import moe.ouom.neriplayer.core.player.prefetch.isOnUnmeteredNetwork
import moe.ouom.neriplayer.core.player.spatial.SPATIAL_REVISION
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.history.toSongItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema

/** 充电并连着 Wi-Fi 时自动预处理；拔掉电源或断开 Wi-Fi 时系统会立即停下它，已经算完的不会丢 */
class AutoPrepareWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        // 有的运营商把移动网络标成不计费，系统的条件拦不住
        if (applicationContext.isOnMobileData()) return Result.retry()
        val player = PreparationPlayer()
        if (!player.awaitApp()) return Result.retry()
        // 设置可能是在别处改的，这次任务已经排上了
        if (!PlayerDependencies.repositories.settingsRepo.settingFlow(AutoSettingsSchema.playback.autoPrepareSongsEnabled).first()) return Result.success()
        if (!player.await()) return Result.retry()
        return if (SongPreparation.runAutomatically(applicationContext) == AutoPrepareEnd.DONE) Result.success() else Result.retry()
    }

    internal companion object {
        private const val WORK_NAME = "auto_song_prepare"
        private const val PERIOD_HOURS = 12L
        private const val BACKOFF_MINUTES = 1L

        /** 重复调用不会打乱已经排好的周期 */
        fun schedule(context: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!enabled) {
                manager.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<AutoPrepareWorker>(PERIOD_HOURS, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.LINEAR, BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

/** 自动预处理哪些歌、哪几项 */
internal class AutoPrepareSongs(private val context: Context) {
    /** 最可能马上听到的排在前面：最近听过的、收藏的，然后是别的歌单 */
    suspend fun all(): List<SongItem> {
        val history = PlayerDependencies.repositories.playHistoryRepo
        val recent = if (history.awaitHistoryLoaded()) history.historyFlow.value.map { it.toSongItem() } else emptyList()
        val repository = LocalPlaylistRepository.getInstance(context)
        val playlists = if (repository.awaitInitialized()) repository.playlists.value else emptyList()
        val favorites = FavoritesPlaylist.firstOrNull(playlists, context)
        return recent + favorites?.songs.orEmpty() + playlists.filter { it !== favorites }.flatMap { it.songs }
    }

    companion object {
        private const val SETUP_WAIT_MS = 5_000L

        /** 用户开着的功能才算，否则算了也看不到；每一项带上算它的版本 */
        suspend fun items(): Map<PrepareItem, String> = buildMap {
            val controller = LyricWordAlignment.controllerOrNull()
            val setup = withTimeoutOrNull(SETUP_WAIT_MS) { controller?.state?.first { it.install != KaraokeInstallState.Unknown } }
            val model = if (setup?.ready == true) controller?.installedAssets?.first()?.version else null
            val revision = LyricWordAlignment.preparerOrNull()?.revision()
            if (model != null && revision != null) put(PrepareItem.LYRICS, versionOf(model, ALIGNER_REVISION, revision))
            if (trackInsightPreferences(PlayerDependencies.repositories.settingsRepo).first().parts.any) {
                put(PrepareItem.MOOD, versionOf(LocalInsightAnalysis.REVISION))
            }
            if (spatialWanted()) put(PrepareItem.SPATIAL, versionOf(SPATIAL_REVISION))
        }

        /** 存满以后不再往里加，否则会把更可能听到的挤掉 */
        private suspend fun spatialWanted(): Boolean = SpatialAudio.supported() &&
            PlayerDependencies.repositories.settingsRepo.settingFlow(AutoSettingsSchema.playback.spatialAudioEnabled).first() &&
            SpatialAudio.store.hasRoom() &&
            // 模型下不来时先不算这一项，不然每首歌都会记成没做好
            SpatialAudio.hasModel { PlayerDependencies.applicationContext.isOnUnmeteredNetwork() }
    }
}
