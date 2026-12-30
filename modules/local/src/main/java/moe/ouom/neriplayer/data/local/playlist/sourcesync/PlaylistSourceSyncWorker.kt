package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import java.util.concurrent.TimeUnit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger

/** 由 AppContainer 绑定的周期同步宿主，避免 :local 反向依赖 :app。 */
interface PlaylistSourceSyncWorkHost {
    /** 返回 false 表示有来源因为网络没拉到，值得过一会儿再试；[isRetry] 时只补上次没拉到的 */
    suspend fun runPeriodicSync(isRetry: Boolean): Boolean
}

object PlaylistSourceSyncWorkHosts {
    @Volatile
    private var host: PlaylistSourceSyncWorkHost? = null

    fun bind(host: PlaylistSourceSyncWorkHost) {
        this.host = host
    }

    internal fun current(): PlaylistSourceSyncWorkHost? = host
}

interface PlaylistSourceSyncScheduler {
    fun updatePeriodicSchedule(enabled: Boolean)
}

internal class WorkManagerPlaylistSourceSyncScheduler(
    private val context: Context
) : PlaylistSourceSyncScheduler {
    override fun updatePeriodicSchedule(enabled: Boolean) {
        runCatching {
            val workManager = WorkManager.getInstance(context.applicationContext)
            if (enabled) {
                workManager.enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    periodicPlaylistSourceSyncRequest()
                )
            } else {
                workManager.cancelUniqueWork(WORK_NAME)
            }
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to update periodic source sync work: enabled=$enabled", error)
        }
    }

    private companion object {
        const val TAG = "PlaylistSourceSyncWork"
    }
}

internal fun periodicPlaylistSourceSyncRequest(): PeriodicWorkRequest =
    PeriodicWorkRequestBuilder<PlaylistSourceSyncWorker>(PERIODIC_INTERVAL_HOURS, TimeUnit.HOURS)
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
        )
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_MINUTES, TimeUnit.MINUTES)
        .addTag(WORK_NAME)
        .build()

private const val WORK_NAME = "neri_playlist_source_sync_periodic"
private const val PERIODIC_INTERVAL_HOURS = 6L

/** 默认只隔半分钟，网络多半还没恢复 */
private const val RETRY_BACKOFF_MINUTES = 20L

class PlaylistSourceSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val host = PlaylistSourceSyncWorkHosts.current() ?: return Result.success()
        return try {
            if (host.runPeriodicSync(isRetry = runAttemptCount > 0)) Result.success() else retryIfAvailable()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "Periodic playlist source sync failed", error)
            retryIfAvailable()
        }
    }

    /** 一直连不上就等下一个周期，不反复唤醒手机 */
    private fun retryIfAvailable(): Result =
        if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()

    private companion object {
        const val TAG = "PlaylistSourceSyncWorker"
        const val MAX_RETRIES = 2
    }
}
