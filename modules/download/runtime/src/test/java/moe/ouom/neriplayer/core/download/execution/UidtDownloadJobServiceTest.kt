package moe.ouom.neriplayer.core.download.execution

import android.app.Application
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionAdmission
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import moe.ouom.neriplayer.core.download.execution.uidt.UidtNotificationOwners
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowJobService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [UidtHostProvider::class, UidtWorkManagerProvider::class])
@OptIn(ExperimentalCoroutinesApi::class)
class UidtDownloadJobServiceTest {
    private val locale = Locale.getDefault()
    private val dispatcher = StandardTestDispatcher()
    private lateinit var controller: ServiceController<UidtDownloadJobService>
    private val service get() = controller.get()
    private val system get() = Shadow.extract<ShadowJobService>(service)
    private val released = CompletableFuture<Thread>()
    private val releasedAll = CompletableFuture<Thread>()
    private data class Stop(val operationId: String, val thread: Thread, val preventReschedule: Boolean)
    private val stopped = CompletableFuture<Stop>()
    private val pending = mutableMapOf<String, CancellableContinuation<DownloadExecutionResult>>()
    private var onCancellation: (String) -> Unit = {}
    private val finished = mutableListOf<String>()
    private var destroyed = false

    @Before
    fun createService() {
        UidtHostProvider.host = object : DownloadExecutionHost by mock(DownloadExecutionHost::class.java) {
            override suspend fun execute(context: Context, operationId: String): DownloadExecutionResult {
                return try {
                    suspendCancellableCoroutine { continuation ->
                        pending[operationId] = continuation
                        continuation.invokeOnCancellation { onCancellation(operationId) }
                    }
                } finally {
                    finished += operationId
                }
            }

            override fun stop(context: Context, operationId: String, preventReschedule: Boolean) {
                stopped.complete(Stop(operationId, Thread.currentThread(), preventReschedule))
            }
        }
        // 先初始化进程级收尾作用域，仅让服务自己的协程使用虚拟时间
        UidtDownloadJobService.markJobFinished("track-1", 1)
        mockConstruction(UidtNotificationOwners::class.java).use { owners ->
            mockStatic(Dispatchers::class.java, CALLS_REAL_METHODS).use { dispatchers ->
                dispatchers.`when`<CoroutineDispatcher> { Dispatchers.IO }.thenReturn(dispatcher)
                controller = Robolectric.buildService(UidtDownloadJobService::class.java).create()
            }
            val notifications = owners.constructed().single()
            doAnswer { released.complete(Thread.currentThread()) }.`when`(notifications).release(anyString())
            doAnswer { releasedAll.complete(Thread.currentThread()) }.`when`(notifications).releaseAll()
        }
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        try {
            if (::controller.isInitialized && !destroyed) destroy()
            dispatcher.scheduler.runCurrent()
        } finally {
            Dispatchers.resetMain()
            Locale.setDefault(locale)
            for (id in 1..3) UidtDownloadJobService.markJobFinished("track-$id", id)
            UidtHostProvider.host = null
            UidtWorkManagerProvider.reset()
        }
    }

    private fun destroy(): Thread {
        controller.destroy()
        destroyed = true
        return releasedAll.get(10, TimeUnit.SECONDS)
    }

    @Test
    fun `job callbacks defer registration and notification releases off the callback thread`() {
        val params = uidtParameters(1)
        val context = mock(Context::class.java)
        val scheduler = mock(JobScheduler::class.java)
        `when`(context.getSystemService(JobScheduler::class.java)).thenReturn(scheduler)
        `when`(context.packageName).thenReturn(service.packageName)
        // 模拟系统列表尚未刷新，只能凭已登记的编号找到任务
        val job = UidtDownloadJobService.buildJobInfo(1, ComponentName(service, UidtDownloadJobService::class.java), "track-1")
        `when`(scheduler.getPendingJob(1)).thenReturn(job)

        assertTrue(service.onStartJob(params))
        assertFalse(UidtDownloadJobService.hasPendingJob(context, "track-1"))
        dispatcher.scheduler.runCurrent()
        assertTrue(UidtDownloadJobService.hasPendingJob(context, "track-1"))
        assertFalse(service.onStopJob(params))
        assertEquals("track-1", stopped.get(10, TimeUnit.SECONDS).operationId)
        assertNotSame(Thread.currentThread(), released.get(10, TimeUnit.SECONDS))
        assertNotSame(Thread.currentThread(), destroy())
    }

    @Implements(value = DownloadExecutionAdmission::class, isInAndroidSdk = false)
    class ActiveTransfer {
        @Implementation
        fun isExecuting(operationId: String) = AudioDownloadManager.operationRegistry.isOperationDownloadActive(operationId)

        @Implementation
        fun markExplicitSchedulerStop(operationId: String) = isExecuting(operationId)
    }

    @Test
    @Config(shadows = [ActiveTransfer::class])
    fun `a user stop protects staging before cancelling the transfer and persists off the caller thread`() {
        val registry = AudioDownloadManager.operationRegistry
        val id = "track-3"
        val key = "active-song"
        val params = uidtParameters(3)
        var pausedAtCancellation = false
        onCancellation = { operationId -> pausedAtCancellation = registry.isExecutionHostPaused(operationId) }
        registry.beginSongDownloadOperation(key, id, attemptId = 1L)
        try {
            assertTrue(service.onStartJob(params))
            dispatcher.scheduler.runCurrent()
            assertTrue(id in pending)
            assertFalse(registry.isExecutionHostPaused(id))

            assertFalse(service.onStopJob(params))
            val (stoppedId, thread, preventReschedule) = stopped.get(10, TimeUnit.SECONDS)
            assertEquals(id, stoppedId)
            assertTrue(preventReschedule)
            assertNotSame(Thread.currentThread(), thread)
            assertTrue(pausedAtCancellation)
            assertNotSame(Thread.currentThread(), released.get(10, TimeUnit.SECONDS))
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf(id), finished)
            assertFalse(system.getIsJobFinished())
        } finally {
            registry.endSongDownloadOperation(key, id)
        }
    }

    @Test
    fun `only a finished download retires its fallback while a retry keeps both jobs`() {
        val work = UidtWorkManagerProvider.work
        assertTrue(service.onStartJob(uidtParameters(1)))
        assertTrue(service.onStartJob(uidtParameters(2)))
        dispatcher.scheduler.runCurrent()
        assertEquals(setOf("track-1", "track-2"), pending.keys)
        verifyNoInteractions(work)

        pending.getValue("track-2").resume(DownloadExecutionResult.Retry)
        dispatcher.scheduler.runCurrent()
        assertTrue(system.getIsRescheduleNeeded())
        verifyNoInteractions(work)

        pending.getValue("track-1").resume(DownloadExecutionResult.Accepted)
        dispatcher.scheduler.runCurrent()
        assertFalse(system.getIsRescheduleNeeded())
        verify(work).cancelUniqueWork("download_execution_track-1")
        verify(work).cancelUniqueWork("download_execution_fallback_track-1")
        verifyNoMoreInteractions(work)
    }

    @Test
    fun `destroying the service suppresses every late job completion`() {
        val callbacks = system
        assertTrue(service.onStartJob(uidtParameters(1)))
        assertTrue(service.onStartJob(uidtParameters(2)))
        dispatcher.scheduler.runCurrent()
        assertEquals(setOf("track-1", "track-2"), pending.keys)

        destroy()
        dispatcher.scheduler.runCurrent()

        assertEquals(listOf("track-1", "track-2"), finished.sorted())
        assertFalse(callbacks.getIsJobFinished())
    }
}
