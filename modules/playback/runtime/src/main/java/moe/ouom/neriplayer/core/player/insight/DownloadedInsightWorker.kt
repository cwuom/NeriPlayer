package moe.ouom.neriplayer.core.player.insight

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository

/**
 * 充电时顺便分析已经下载、还没有结论的歌，播放时就能直接看到。
 *
 * 只读本机文件与歌词，不联网；拔掉电源时系统会立即停下它，已经算完的不会丢。
 */
class DownloadedInsightWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        if (!PlayerDependencies.isInitialized()) return Result.retry()
        val parts = trackInsightPreferences(PlayerDependencies.repositories.settingsRepo).first().parts
        if (!parts.any) return Result.success()
        val completed = withTimeoutOrNull(BUDGET_MS) { analyzeAll(parts) } != null
        // 系统只给一次后台任务十分钟，没做完的稍后接着来
        return if (completed) Result.success() else Result.retry()
    }

    private suspend fun analyzeAll(parts: InsightParts) {
        val port = AppLocalInsightPort(
            context = ::getApplicationContext,
            repository = { TrackInsightRepository.getInstance(applicationContext) },
            durationMs = { null },
            readLyrics = { song, _ -> PlayerManagerPlayingMediaPort.storedLyrics(song) }
        )
        val analysis = LocalInsightAnalysis(port, AppLocalInsightPort.analysisDispatcher, background = true)
        val songs = awaitDownloads()
        NPLogger.i(TAG, "开始检查已下载的歌曲: ${songs.size} 首")
        for (song in songs) {
            analysis.refresh(song.stableKey(), song, parts, allowNetworkLyrics = false) {
                if (port.shouldDeferAnalysis()) null else downloadedAudio(song)
            }
        }
    }

    /** 进程刚启动时下载目录还在读取。 */
    private suspend fun awaitDownloads(): List<SongItem> = withContext(Dispatchers.IO) {
        withTimeoutOrNull(CATALOG_WAIT_MS) {
            var songs = PlayerDependencies.downloads.downloadedSongs()
            while (songs.isEmpty()) {
                delay(CATALOG_POLL_MS)
                songs = PlayerDependencies.downloads.downloadedSongs()
            }
            songs
        }.orEmpty()
    }

    private suspend fun downloadedAudio(song: SongItem): TrackAudio? = withContext(Dispatchers.IO) {
        PlayerDependencies.downloads.getLocalPlaybackUri(applicationContext, song)?.let(TrackAudio::Local)
    }

    companion object {
        private const val TAG = "TrackInsight"
        private const val WORK_NAME = "downloaded_track_insight"
        private const val PERIOD_HOURS = 12L
        private const val FIRST_DELAY_MINUTES = 15L
        private const val BACKOFF_MINUTES = 1L
        private const val BUDGET_MS = 8 * 60_000L
        private const val CATALOG_WAIT_MS = 30_000L
        private const val CATALOG_POLL_MS = 1_000L

        /** 功能关闭时撤销任务；重复调用不会打乱已经排好的周期。 */
        internal fun schedule(context: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!enabled) {
                manager.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<DownloadedInsightWorker>(PERIOD_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
                .setInitialDelay(FIRST_DELAY_MINUTES, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.LINEAR, BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
