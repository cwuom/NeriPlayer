package moe.ouom.neriplayer.core.recognition

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.platform.recognition.session.LiveAudioException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class SystemAudioCaptureServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `a start without consent only stops the service`() {
        val service = Robolectric.buildService(SystemAudioCaptureService::class.java).create().get()
        service.onStartCommand(SystemAudioCaptureService.stopIntent(context), 0, 1)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    /** 还没起来就被停掉：先转成前台服务再退出，不然系统会让应用崩溃 */
    @Test
    fun `stopping before the service is up lets it come up first`() {
        SystemAudioCaptureService.start(context, Intent(), session = 1)
        val started = shadowOf(context as Application).nextStartedService
        SystemAudioCaptureService.stop(context, session = 1)
        assertNull(shadowOf(context).nextStoppedService)

        val service = Robolectric.buildService(SystemAudioCaptureService::class.java, started).create().startCommand(0, 1).get()
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(SystemAudioCaptureService.Capture.Ended, SystemAudioCaptureService.capture.value)
    }

    @Test
    fun `the notification can stop the listening`() {
        val notification = RecognitionNotifications.ongoing(
            context, R.string.song_recognition_notification_listening, SystemAudioCaptureService.stopIntent(context)
        )
        val stop = notification.actions.single()
        assertEquals(context.getString(R.string.song_recognition_stop), stop.title)
        val target = shadowOf(stop.actionIntent)
        assertTrue(target.isService)
        assertEquals(SystemAudioCaptureService::class.java.name, target.savedIntent.component?.className)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }

    /** 录够之后自己收起录制，服务要留到得出结果；用户从状态栏收回录制才是不听了 */
    @Test
    fun `only a projection stopped by the user ends the service`() {
        allowProjections()
        SystemAudioCaptureService.start(context, Intent(), session = 1)
        val running = Robolectric.buildService(
            SystemAudioCaptureService::class.java, shadowOf(context as Application).nextStartedService
        ).create().startCommand(0, 1)
        val service = running.get()
        assertEquals(context.getString(R.string.song_recognition_notification_listening), shownTitle())
        val capture = SystemAudioCaptureService.capture.value as SystemAudioCaptureService.Capture.Ready

        capture.release()
        verify(capture.projection).stop()
        service.onProjectionStopped(capture)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals(context.getString(R.string.song_recognition_matching), shownTitle())

        // 另一个窗口里又开始了一次：旧的那次停下时，服务已经是新的了
        val newer = startAgain(service, session = 2)
        service.onProjectionStopped(capture)
        SystemAudioCaptureService.stop(context, session = 1)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertNull(shadowOf(context).nextStoppedService)

        service.onProjectionStopped(newer)
        assertTrue(shadowOf(service).isStoppedBySelf)
        running.destroy()
        assertEquals(SystemAudioCaptureService.Capture.Ended, SystemAudioCaptureService.capture.value)
    }

    /** 另一个窗口刚开始、服务还没收到命令时，旧的那次来收尾 */
    @Test
    fun `an old session cannot cancel the one that is starting`() {
        allowProjections()
        SystemAudioCaptureService.start(context, Intent(), session = 1)
        val running = Robolectric.buildService(
            SystemAudioCaptureService::class.java, shadowOf(context as Application).nextStartedService
        ).create().startCommand(0, 1)

        SystemAudioCaptureService.start(context, Intent(), session = 2)
        SystemAudioCaptureService.stop(context, session = 1)
        assertNull(shadowOf(context).nextStoppedService)
        running.get().onStartCommand(shadowOf(context).nextStartedService, 0, 2)
        assertEquals(2L, (SystemAudioCaptureService.capture.value as SystemAudioCaptureService.Capture.Ready).session)

        SystemAudioCaptureService.stop(context, session = 2)
        assertNotNull(shadowOf(context).nextStoppedService)
        running.destroy()
    }

    /** 没有用户点过同意，Robolectric 给不出能用的录制，换成假的 */
    private fun allowProjections() {
        val manager = mock(MediaProjectionManager::class.java)
        `when`(manager.getMediaProjection(anyInt(), any())).thenAnswer { mock(MediaProjection::class.java) }
        shadowOf(context as Application).setSystemService(Context.MEDIA_PROJECTION_SERVICE, manager)
    }

    private fun shownTitle(): CharSequence? =
        shadowOf(context.getSystemService(NotificationManager::class.java))
            .getNotification(RecognitionNotifications.CAPTURE_ID)?.extras?.getCharSequence(Notification.EXTRA_TITLE)

    private fun startAgain(service: SystemAudioCaptureService, session: Long): SystemAudioCaptureService.Capture.Ready {
        SystemAudioCaptureService.start(context, Intent(), session)
        service.onStartCommand(shadowOf(context as Application).nextStartedService, 0, 2)
        return SystemAudioCaptureService.capture.value as SystemAudioCaptureService.Capture.Ready
    }

    /** 系统没有给录音权的时候要明确报错，不能一直停在等待里 */
    @Test
    fun `a refused capture is reported and leaves no service behind`() = runBlocking {
        val failure = CompletableDeferred<Throwable?>()
        val listening = launch {
            failure.complete(runCatching { SystemAudio(context, Intent()).listen { _, _ -> true } }.exceptionOrNull())
        }
        withTimeout(10_000) {
            SystemAudioCaptureService.capture.first { it is SystemAudioCaptureService.Capture.Starting }
        }
        SystemAudioCaptureService.capture.value = SystemAudioCaptureService.Capture.Ended

        assertTrue(withTimeout(10_000) { failure.await() } is LiveAudioException)
        listening.join()
        val started = shadowOf(context as Application).nextStartedService
        assertEquals(SystemAudioCaptureService::class.java.name, started.component?.className)
        assertEquals(started.component, shadowOf(context).nextStoppedService.component)
    }
}
