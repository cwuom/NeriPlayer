package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import java.util.concurrent.TimeUnit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger

/** 由 AppContainer 绑定的周期同步宿主，避免 :local 反向依赖 :app。 */
interface PlaylistSourceSyncWorkHost {
    suspend fun runPeriodicSync(): Boolean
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
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
                val request = PeriodicWorkRequestBuilder<PlaylistSourceSyncWorker>(
                    PERIODIC_INTERVAL_HOURS,
                    TimeUnit.HOURS
                )
                    .setConstraints(constraints)
                    .addTag(WORK_NAME)
                    .build()
                workManager.enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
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
        const val WORK_NAME = "neri_playlist_source_sync_periodic"
        const val PERIODIC_INTERVAL_HOURS = 6L
    }
}

class PlaylistSourceSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val host = PlaylistSourceSyncWorkHosts.current() ?: return Result.success()
        return try {
            host.runPeriodicSync()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "Periodic playlist source sync failed", error)
            Result.retry()
        }
    }

    private companion object {
        const val TAG = "PlaylistSourceSyncWorker"
    }
}
