package moe.ouom.neriplayer.core.download.execution

import android.app.Application
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkerParameters
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import moe.ouom.neriplayer.core.player.download.network.DownloadParallelismController
import moe.ouom.neriplayer.core.player.download.network.resolveDownloadDispatchWindow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DownloadKeepAliveSystemTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun resetWorkManager() = UidtWorkManagerProvider.reset()

    @Test
    @Config(sdk = [35], shadows = [UidtWorkManagerProvider::class])
    fun `retiring a fallback cancels only the two legacy jobs for that download`() {
        ForegroundDownloadWorker.cancelFallback(context, "  track-17  ")

        val work = UidtWorkManagerProvider.work
        verify(work).cancelUniqueWork("download_execution_track-17")
        verify(work).cancelUniqueWork("download_execution_fallback_track-17")
        verify(work, never()).cancelUniqueWork(ForegroundDownloadWorker.PUMP_WORK_NAME)
        verifyNoMoreInteractions(work)
    }

    @Implements(value = DownloadParallelismController::class, isInAndroidSdk = false)
    class FixedParallelism {
        @Implementation
        fun current(context: Context): Int {
            check(context === context.applicationContext)
            return 2
        }
    }

    @Test
    @Config(sdk = [35], shadows = [UidtWorkManagerProvider::class, FixedParallelism::class])
    fun `startup keeps the lowest transfer job ids and rearms the shared pump once`() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val component = ComponentName(context, UidtDownloadJobService::class.java)
        val limit = resolveDownloadDispatchWindow(2)
        val ids = List(limit + 2) { UidtDownloadJobService.UIDT_JOB_ID_MIN + it }
        val other = JobInfo.Builder(1, ComponentName(context, "other.Service")).setOverrideDeadline(1L).build()
        try {
            assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(other))
            for (id in ids.asReversed()) {
                val job = UidtDownloadJobService.buildJobInfo(id, component, "transfer-$id")
                assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(job))
            }

            assertEquals(2, UidtDownloadJobService.trimPendingJobs(context))
            assertEquals(listOf(other.id) + ids.take(limit), scheduler.allPendingJobs.map { it.id }.sorted())
            assertEquals(0, UidtDownloadJobService.trimPendingJobs(context))
            val work = UidtWorkManagerProvider.work
            verify(work).enqueueUniqueWork(
                eq(ForegroundDownloadWorker.PUMP_WORK_NAME) ?: "",
                eq(ExistingWorkPolicy.APPEND_OR_REPLACE) ?: ExistingWorkPolicy.KEEP,
                any(OneTimeWorkRequest::class.java) ?: ForegroundDownloadWorker.buildPumpRequest()
            )
            verifyNoMoreInteractions(work)
        } finally {
            (ids + other.id).forEach(scheduler::cancel)
            ForegroundDownloadWorker.cancelAllOwned(context)
        }
    }

    @Test
    @Config(sdk = [28, 30])
    fun `the directory migration can start as expedited work before android 12`() {
        val worker = ManagedDownloadMigrationWorker(context, mock(WorkerParameters::class.java))

        val info = runBlocking { worker.getForegroundInfo() }

        val channel = context.getSystemService(NotificationManager::class.java)
            .getNotificationChannel(info.notification.channelId)
        assertNotNull(channel)
        assertTrue(info.notificationId != 0)
    }

    @Test
    @Config(sdk = [35])
    fun `UIDT start callbacks count each scheduled job only once across index refreshes`() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val component = ComponentName(context, UidtDownloadJobService::class.java)
        val service = UidtDownloadJobService
        val firstId = service.UIDT_JOB_ID_MIN
        repeat(4) { index ->
            val operation = "operation-$index"
            val job = service.buildJobInfo(firstId + index, component, operation)
            assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(job))
        }
        assertTrue(service.hasPendingJob(context, "operation-0"))
        repeat(4) { index ->
            repeat(2) { service.markJobStarted("operation-$index", firstId + index) }
        }
        assertEquals(4, service.pendingJobCountForTest(context))
        repeat(4) { index ->
            val operation = "new-$index"
            val job = service.buildJobInfo(firstId + 4 + index, component, operation)
            assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(job))
            service.markJobStarted(operation, job.id)
            service.markJobStarted(operation, job.id)
        }
        assertEquals(8, service.pendingJobCountForTest(context))
        scheduler.cancel(firstId)
        service.markJobFinished("operation-0", firstId)
        assertEquals(7, service.pendingJobCountForTest(context))
        service.cancelAllOwned(context)
    }

    @Test
    @Config(sdk = [35])
    fun `only the app's own transfer jobs count as keeping the process alive`() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        assertFalse(UidtDownloadJobService.hasAnyJob(context))

        val other = JobInfo.Builder(1, ComponentName(context, "other.Service")).setOverrideDeadline(1L).build()
        assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(other))
        assertFalse(UidtDownloadJobService.hasAnyJob(context))

        val transfer = UidtDownloadJobService.buildJobInfo(
            jobId = UidtDownloadJobService.UIDT_JOB_ID_MIN,
            component = ComponentName(context, UidtDownloadJobService::class.java),
            operationId = "operation-01"
        )
        assertEquals(JobScheduler.RESULT_SUCCESS, scheduler.schedule(transfer))
        assertTrue(UidtDownloadJobService.hasAnyJob(context))
    }
}
