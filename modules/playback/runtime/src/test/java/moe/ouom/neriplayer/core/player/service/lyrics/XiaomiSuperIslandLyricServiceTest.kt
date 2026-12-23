package moe.ouom.neriplayer.core.player.service.lyrics

import android.app.Application
import android.app.Notification
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class XiaomiSuperIslandLyricServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `lyrics that resume before a late stop request keep the service in the foreground`() {
        val controller = Robolectric.buildService(XiaomiSuperIslandLyricService::class.java).create()
        val service = controller.get()
        val shadow = shadowOf(service)
        try {
            publish()
            service.deliver(XiaomiSuperIslandLyricService.ACTION_PUBLISH, startId = 1)
            assertNotNull(shadow.lastForegroundNotification)

            XiaomiSuperIslandLyricService.stop(context)
            publish()
            service.deliver(XiaomiSuperIslandLyricService.ACTION_STOP, startId = 2)
            assertFalse(shadow.isStoppedBySelf)
            service.deliver(XiaomiSuperIslandLyricService.ACTION_PUBLISH, startId = 3)
            assertFalse(shadow.isStoppedBySelf)

            XiaomiSuperIslandLyricService.stop(context)
            service.deliver(XiaomiSuperIslandLyricService.ACTION_STOP, startId = 4)
            assertTrue(shadow.isStoppedBySelf)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `an island shown again after a cancelled stop can still be stopped`() {
        val controller = Robolectric.buildService(XiaomiSuperIslandLyricService::class.java).create()
        val application = shadowOf(context as Application)
        try {
            controller.get().deliver(XiaomiSuperIslandLyricService.ACTION_PUBLISH, startId = 1)
            publish()
            controller.get().deliver(XiaomiSuperIslandLyricService.ACTION_PUBLISH, startId = 2)
            application.clearStartedServices()

            XiaomiSuperIslandLyricService.stop(context)

            assertEquals(XiaomiSuperIslandLyricService.ACTION_STOP, application.nextStartedService?.action)
        } finally {
            controller.destroy()
        }
    }

    private fun publish() = XiaomiSuperIslandLyricService.publish(
        context,
        Notification.Builder(context, "lyrics").setSmallIcon(android.R.drawable.ic_media_play).build()
    )

    private fun XiaomiSuperIslandLyricService.deliver(action: String, startId: Int) {
        onStartCommand(Intent(action), 0, startId)
    }
}
