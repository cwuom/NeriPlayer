package moe.ouom.neriplayer.core.player.prepare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.assets.openApp
import moe.ouom.neriplayer.core.player.host.PlayerDependencies

private const val TAG = "SongPrepare"
private const val WORK_NAME = "song_prepare"
private const val AFTER_NETWORK_KEY = "after_network"
private const val CHANNEL_ID = "song_prepare"
private const val NOTIFICATION_ID = 0x6200_0001
private const val BACKOFF_MINUTES = 10L
private const val READY_CHECKS = 30
private const val READY_CHECK_MS = 1_000L
private const val UPDATE_INTERVAL_MS = 1_000L

/** 在后台一首一首地预处理；应用退到后台、被系统收走以后，从没做完的那首接着来 */
class SongPrepareWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        if (!awaitPreparationReady()) return Result.retry()
        running.set(id)
        val end = try {
            coroutineScope {
                val updates = launch { showProgress() }
                try {
                    SongPreparation.run(applicationContext)
                } finally {
                    updates.cancel()
                }
            }
        } finally {
            running.compareAndSet(id, null)
        }
        return when (end) {
            PrepareEnd.DONE -> Result.success()
            PrepareEnd.NEEDS_NETWORK -> {
                continueOnWifi()
                Result.success()
            }
            PrepareEnd.LATER, null -> Result.retry()
        }
    }

    /** 系统认为可以下载而应用不这么认为时，隔一阵再试，免得两边来回空转 */
    private fun continueOnWifi() {
        val again = inputData.getBoolean(AFTER_NETWORK_KEY, false)
        val request = request(NetworkType.UNMETERED, delayMinutes = if (again) BACKOFF_MINUTES else 0L)
        WorkManager.getInstance(applicationContext).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    private suspend fun showProgress() {
        SongPreparation.controllerOrNull()?.progress?.collect { progress ->
            if (progress.working) show(progress)
            delay(UPDATE_INTERVAL_MS)
        }
    }

    /** 系统不让转到前台时照常处理，只是没有通知，也更容易被系统打断 */
    private suspend fun show(progress: PrepareProgress) {
        try {
            setForeground(foregroundInfo(LanguageManager.applyLanguage(applicationContext), progress))
        } catch (error: CancellationException) {
            throw error
        } catch (error: IllegalStateException) {
            NPLogger.w(TAG, "preparation notification not shown: ${error.message}")
        }
    }

    private fun foregroundInfo(context: Context, progress: PrepareProgress): ForegroundInfo {
        val notification = notificationFor(context, progress)
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun notificationFor(context: Context, progress: PrepareProgress): Notification {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(CoreCommonR.string.song_prepare_channel), NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(AppIconStore.notificationIconRes(context))
            .setContentTitle(context.getString(CoreCommonR.string.song_prepare_progress, progress.finished, progress.total))
            .setContentText(context.describe(progress))
            .setProgress(progress.total, progress.finished, false)
            .setContentIntent(openApp(context))
            .addAction(0, context.getString(CoreCommonR.string.player_pause), WorkManager.getInstance(context).createCancelPendingIntent(id))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    internal companion object {
        /** 正在做的那一次 */
        private val running = AtomicReference<UUID?>()

        fun schedule(context: Context): PrepareSchedule = object : PrepareSchedule {
            override fun start() {
                // 正在做的那次可能刚好要收尾，所以在它后面再排一次；没有要做的会马上结束
                val policy = if (running.get() == null) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
                WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request(NetworkType.NOT_REQUIRED))
            }

            override fun cancel() {
                WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            }
        }

        private fun request(network: NetworkType, delayMinutes: Long = 0L): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<SongPrepareWorker>()
                .setInputData(workDataOf(AFTER_NETWORK_KEY to (network == NetworkType.UNMETERED)))
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(network).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
                )
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.LINEAR, BACKOFF_MINUTES, TimeUnit.MINUTES)
                .build()
    }
}

/** 系统单独拉起进程时，播放器还在读上次的状态 */
internal suspend fun awaitPreparationReady(): Boolean = withTimeoutOrNull(READY_CHECKS * READY_CHECK_MS) {
    while (!PlayerDependencies.isInitialized() || !PlayerManager.initialized) delay(READY_CHECK_MS)
    true
} == true

private fun Context.describe(progress: PrepareProgress): String = when (progress.hold) {
    PrepareHold.POWER_SAVER -> getString(CoreCommonR.string.song_prepare_hold_power_saver)
    PrepareHold.HOT -> getString(CoreCommonR.string.song_prepare_hold_hot)
    null -> progress.song?.name.orEmpty()
}
