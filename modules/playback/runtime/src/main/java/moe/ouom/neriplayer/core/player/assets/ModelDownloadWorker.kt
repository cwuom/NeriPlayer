package moe.ouom.neriplayer.core.player.assets

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.Collections
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.core.player.prefetch.isOnUnmeteredNetwork
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState

private const val TAG = "ModelDownload"
private const val MODEL_KEY = "model"
private const val CHANNEL_ID = "model_download"
private const val MAX_ATTEMPTS = 5
private const val BACKOFF_SECONDS = 30L
private const val NOTIFICATION_INTERVAL_MS = 1_000L
private const val REFUSED_INTERVAL_MS = 30_000L

/**
 * 模型下载期间在通知栏显示进度，应用退到后台也不会被停掉
 *
 * 断网时系统会停下它，恢复联网后重新启动，从上次断开的地方接着下
 */
class ModelDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result {
        val model = ModelDownload.entries.firstOrNull { it.name == inputData.getString(MODEL_KEY) } ?: return Result.failure()
        if (!PlayerDependencies.isInitialized()) return Result.retry()
        running += model
        return try {
            follow(model).toResult()
        } finally {
            running -= model
        }
    }

    private suspend fun follow(model: ModelDownload): ModelDownloadOutcome {
        val task = withContext(Dispatchers.IO) { taskFor(model) } ?: return ModelDownloadOutcome.GIVE_UP
        var nextUpdate = 0L
        // 总控的方法都要在主线程调用
        return withContext(Dispatchers.Main.immediate) {
            task.run(restarted = runAttemptCount > 0) { download ->
                val now = SystemClock.elapsedRealtime()
                if (now >= nextUpdate) {
                    nextUpdate = now + if (show(model, download)) NOTIFICATION_INTERVAL_MS else REFUSED_INTERVAL_MS
                }
            }
        }
    }

    /** 系统不让转到前台时照常下载，只是没有通知，过一会儿再试 */
    private suspend fun show(model: ModelDownload, download: KaraokeInstallState.Downloading): Boolean = try {
        setForeground(foregroundInfo(applicationContext, model, download))
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: IllegalStateException) {
        NPLogger.w(TAG, "download notification not shown: ${error.message}")
        false
    }

    private fun ModelDownloadOutcome.toResult(): Result = when (this) {
        ModelDownloadOutcome.DONE -> Result.success()
        ModelDownloadOutcome.TRY_LATER -> if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        ModelDownloadOutcome.GIVE_UP -> Result.failure()
    }

    internal companion object {
        /** 正在跟着下载走的任务；它自己恢复的下载不用再排一个 */
        private val running = Collections.synchronizedSet(EnumSet.noneOf(ModelDownload::class.java))

        fun work(context: Context): ModelDownloadWork = object : ModelDownloadWork {
            override fun start(model: ModelDownload) {
                if (model in running) return
                val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                    .setInputData(workDataOf(MODEL_KEY to model.name))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(context.networkToContinueOn()).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(model.workName, ExistingWorkPolicy.REPLACE, request)
            }

            override fun cancel(model: ModelDownload) {
                if (model !in running) WorkManager.getInstance(context).cancelUniqueWork(model.workName)
            }
        }
    }
}

/** 在 Wi-Fi 下开始的下载，断开后等到有 Wi-Fi 再继续，不改用流量 */
private fun Context.networkToContinueOn(): NetworkType =
    if (isOnUnmeteredNetwork()) NetworkType.UNMETERED else NetworkType.CONNECTED

private fun taskFor(model: ModelDownload): ModelDownloadTask? = when (model) {
    ModelDownload.WORD_ALIGNMENT -> LyricWordAlignment.controllerOrNull()?.let { ModelDownloadTask(it.downloads, it::download) }
    ModelDownload.VOCAL_SEPARATION -> Karaoke.controllerOrNull()?.let { controller ->
        ModelDownloadTask(controller.downloads) { controller.install(thenEnable = false) }
    }
}

private fun foregroundInfo(context: Context, model: ModelDownload, download: KaraokeInstallState.Downloading): ForegroundInfo {
    val notification = notificationFor(LanguageManager.applyLanguage(context), model, download)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ForegroundInfo(model.notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } else {
        ForegroundInfo(model.notificationId, notification)
    }
}

private fun notificationFor(context: Context, model: ModelDownload, download: KaraokeInstallState.Downloading): Notification {
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(
            CHANNEL_ID,
            context.getString(CoreCommonR.string.model_download_channel),
            NotificationManager.IMPORTANCE_LOW
        )
    )
    val sized = download.totalBytes > 0L
    val text = if (sized) {
        "${formatFileSize(download.downloadedBytes)} / ${formatFileSize(download.totalBytes)}"
    } else {
        context.getString(CoreCommonR.string.karaoke_downloading_connecting)
    }
    return NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(AppIconStore.notificationIconRes(context))
        .setContentTitle(context.getString(model.title))
        .setContentText(text)
        .setProgress(PROGRESS_STEPS, (download.fraction * PROGRESS_STEPS).toInt(), !sized)
        .setContentIntent(openApp(context))
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .build()
}

private const val PROGRESS_STEPS = 1_000

private fun openApp(context: Context): PendingIntent? =
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
