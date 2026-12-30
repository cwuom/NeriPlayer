package moe.ouom.neriplayer.data.sync.work

import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.sync.host.SyncPlaybackActivity
import moe.ouom.neriplayer.data.sync.schedule.SyncWorkSchedulingPolicy

internal class SyncWorkScheduler(
    private val workerClass: Class<out ListenableWorker>,
    private val workName: String,
    private val periodicName: String,
    private val manager: () -> WorkManager,
    private val automaticAllowed: () -> Boolean,
    private val markMutation: () -> Unit
) {
    fun scheduleFollowUp(appStartup: Boolean, delayMs: Long, playbackActive: Boolean = appStartup && SyncPlaybackActivity.isActive) {
        // 播放中只允许一次启动补做绕过延迟，不能让每次保存进度都续上启动豁免
        scheduleDelayed(false, false, delayMs, true, appStartup, playbackFollowUp = appStartup && playbackActive)
    }

    fun scheduleDelayed(
        userAction: Boolean, mark: Boolean, delayMs: Long, append: Boolean,
        appStartup: Boolean = false, playbackFollowUp: Boolean = false
    ) {
        if (mark) markMutation()
        if (!userAction && !automaticAllowed()) return
        // 启动同步不能被等待播放结束的变更任务挡住，同一次启动请求仍按唯一任务去重
        val uniqueName = if (appStartup) "${workName}_startup" else workName
        manager().enqueueUniqueWork(uniqueName, delayedPolicy(userAction, append), delayedRequest(userAction, delayMs, appStartup, playbackFollowUp))
        NPLogger.d(TAG, "Sync requested: name=$uniqueName, delayMs=$delayMs, userAction=$userAction, append=$append")
    }

    fun delayedRequest(userAction: Boolean, delayMs: Long, appStartup: Boolean = false, playbackFollowUp: Boolean = false): OneTimeWorkRequest =
        SyncWorkRequests.delayed(workerClass, workName, userAction, delayMs, appStartup, playbackFollowUp)

    fun schedulePeriodic() {
        val request = SyncWorkRequests.periodic(workerClass, periodicName)
        // 沿用已有的周期，只换任务要求；用 KEEP 的话升级上来的用户一直是旧要求
        manager().enqueueUniquePeriodicWork(periodicName, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancel() {
        manager().cancelAllWorkByTag(workName)
        manager().cancelAllWorkByTag(periodicName)
        NPLogger.i(TAG, "Cancelled scheduled sync: name=$workName")
    }

    fun syncNow() {
        val request = SyncWorkRequests.immediate(workerClass, workName)
        manager().enqueue(request)
    }

    companion object {
        private const val TAG = "SyncWorker"

        fun delayedPolicy(userAction: Boolean, append: Boolean): ExistingWorkPolicy =
            if (SyncWorkSchedulingPolicy.append(userAction, append)) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
    }
}
