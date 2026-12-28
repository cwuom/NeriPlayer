package moe.ouom.neriplayer.core.download.execution

import android.app.Application
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkerParameters
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DownloadKeepAliveSystemTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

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
