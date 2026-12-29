package moe.ouom.neriplayer.core.download.execution

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.ContextWrapper
import android.os.PersistableBundle
import androidx.work.ForegroundInfo
import androidx.work.ForegroundUpdater
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.download.execution.notification.DOWNLOAD_EXECUTION_NOTIFICATION_CHANNEL_ID
import moe.ouom.neriplayer.core.download.execution.notification.DOWNLOAD_EXECUTION_NOTIFICATION_ID
import moe.ouom.neriplayer.core.download.execution.notification.DownloadExecutionNotificationSnapshot
import moe.ouom.neriplayer.core.download.execution.notification.buildDownloadExecutionNotification
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.execution.uidt.UidtNotificationOwners
import moe.ouom.neriplayer.core.download.execution.worker.DownloadExecutionNotificationIds
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowJobService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadExecutionNotificationLocaleTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val savedLanguage = LanguageManager.getCurrentLanguage(context)
    private val savedLocale = Locale.getDefault()

    @After
    fun restoreLanguage() {
        LanguageManager.setLanguage(context, savedLanguage)
        Locale.setDefault(savedLocale)
    }

    @Test
    @Config(sdk = [34])
    fun `both hosts share one progress card that becomes determinate when the total is known`() {
        val unknown = DownloadExecutionNotificationSnapshot(totalSongs = 1, remainingSongs = 1, hasWork = true)
        val initial = buildDownloadExecutionNotification(context, unknown)
        val updated = buildDownloadExecutionNotification(context, unknown.copy(overallPercentage = 48))

        assertEquals(DownloadExecutionNotificationIds.foreground("first"), DownloadExecutionNotificationIds.uidt("second"))
        assertEquals(true, initial.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals(false, updated.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals(100, updated.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(48, updated.extras.getInt(Notification.EXTRA_PROGRESS))
    }

    @Implements(JobService::class)
    class RecordingJobService : ShadowJobService() {
        val finished = CountDownLatch(1)
        var postedId: Int? = null
        var endPolicy: Int? = null

        @Implementation
        override fun setNotification(params: JobParameters, id: Int, notification: Notification, policy: Int) {
            check(params.jobId > 0 && notification.category == Notification.CATEGORY_PROGRESS)
            postedId = id
            endPolicy = policy
            // 已收到系统通知请求，不启动实际下载
            throw CancellationException()
        }

        @Implementation
        override fun jobFinished(params: JobParameters, wantsReschedule: Boolean) {
            super.jobFinished(params, wantsReschedule)
            finished.countDown()
        }
    }

    @Test
    @Config(sdk = [34], shadows = [RecordingJobService::class])
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `ending a user initiated job leaves the shared foreground notification in place`() {
        val params = mock(JobParameters::class.java)
        `when`(params.jobId).thenReturn(42)
        `when`(params.extras).thenReturn(PersistableBundle().apply {
            putString(UidtDownloadJobService.OPERATION_ID_KEY, "job-song")
        })
        // 隔离进程级通知观察者，只记录交给系统的卡片和结束策略
        mockConstruction(UidtNotificationOwners::class.java).use {
            val controller = Robolectric.buildService(UidtDownloadJobService::class.java).create()
            val service = controller.get()
            val system = Shadow.extract<RecordingJobService>(service)
            Dispatchers.setMain(Dispatchers.Unconfined)
            try {
                assertTrue(service.onStartJob(params))
                assertTrue(system.finished.await(10, TimeUnit.SECONDS))
                assertEquals(DownloadExecutionNotificationIds.foreground("worker-song"), system.postedId)
                assertEquals(JobService.JOB_END_NOTIFICATION_POLICY_DETACH, system.endPolicy)
            } finally {
                Dispatchers.resetMain()
                controller.destroy()
            }
        }
    }

    /**
     * createForegroundInfo 换掉共用的通知编号或渠道就会红：通知栏多出一张不再更新的下载卡片
     * buildDownloadExecutionNotification 去掉 setOnlyAlertOnce(true) 也会红：渠道开了声音的用户，每刷新一次进度就响一次
     */
    @Test
    fun `the background worker shows the shared card and progress updates do not alert again`() = runBlocking {
        // 进程级通知观察者会留着这个上下文，用例结束后的刷新只能落到替身上
        val notifications = mock(NotificationManager::class.java)
        val workerContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? =
                if (name == NOTIFICATION_SERVICE) notifications else super.getSystemService(name)
        }
        val shown = mutableListOf<ForegroundInfo>()
        val params = mock(WorkerParameters::class.java)
        `when`(params.id).thenReturn(UUID.randomUUID())
        `when`(params.inputData).thenReturn(workDataOf(ForegroundDownloadWorker.OPERATION_ID_KEY to "worker-song"))
        `when`(params.foregroundUpdater).thenReturn(ForegroundUpdater { _, _, info ->
            shown += info
            // 已收到系统前台请求，不启动实际下载
            throw IOException("stop before the transfer")
        })
        val fixture = DownloadExecutionRoomFixture()
        val previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        try {
            ForegroundDownloadWorker(workerContext, params).doWork()
        } finally {
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }

        val card = shown.single()
        assertEquals("the job service posts to another card", DownloadExecutionNotificationIds.uidt("job-song"), card.notificationId)
        assertEquals("progress goes to another card", DOWNLOAD_EXECUTION_NOTIFICATION_ID, card.notificationId)
        assertEquals(DOWNLOAD_EXECUTION_NOTIFICATION_CHANNEL_ID, card.notification.channelId)
        assertEquals(Notification.FLAG_ONLY_ALERT_ONCE, card.notification.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    @Test
    fun `existing download host localizes every rebuilt notification after language changes`() {
        val snapshot = DownloadExecutionNotificationSnapshot(
            totalSongs = 3,
            completedSongs = 1,
            remainingSongs = 2,
            currentSong = "用户的歌曲",
            hasWork = true
        )
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        for ((language, title, channel) in listOf(
            Triple(LanguageManager.Language.ENGLISH, "Downloading", "Downloads"),
            Triple(LanguageManager.Language.CHINESE, "下载中", "下载任务"),
            Triple(LanguageManager.Language.ENGLISH, "Downloading", "Downloads")
        )) {
            LanguageManager.setLanguage(context, language)
            val notification = buildDownloadExecutionNotification(context, snapshot)
            assertEquals(title, notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals("用户的歌曲", notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
            val notificationChannel = checkNotNull(
                manager.getNotificationChannel(DOWNLOAD_EXECUTION_NOTIFICATION_CHANNEL_ID)
            )
            assertEquals(channel, notificationChannel.name)
        }
    }
}
