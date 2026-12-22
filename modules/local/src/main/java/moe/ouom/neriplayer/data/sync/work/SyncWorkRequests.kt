package moe.ouom.neriplayer.data.sync.work

import androidx.work.Constraints
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

internal object SyncWorkRequests {
    // 没网时让系统等到联网再叫醒；不加的话任务会照常启动、发现没网、再排下一次，白白耗电
    private val whenOnline = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun delayed(
        worker: Class<out ListenableWorker>,
        tag: String,
        userAction: Boolean,
        delayMs: Long,
        appStartup: Boolean = false
    ): OneTimeWorkRequest =
        OneTimeWorkRequest.Builder(worker).setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setConstraints(whenOnline).addTag(tag).setInputData(workDataOf(
                "trigger_by_user_action" to userAction,
                "trigger_by_app_startup" to appStartup
            )).build()

    fun periodic(worker: Class<out ListenableWorker>, tag: String): PeriodicWorkRequest =
        PeriodicWorkRequest.Builder(worker, 1, TimeUnit.HOURS, 15, TimeUnit.MINUTES)
            .setConstraints(whenOnline).addTag(tag).build()

    fun immediate(worker: Class<out ListenableWorker>, providerTag: String): OneTimeWorkRequest = OneTimeWorkRequest.Builder(worker)
        .setConstraints(whenOnline).addTag("sync_now").addTag(providerTag).setInputData(workDataOf("force_sync" to true)).build()
}
