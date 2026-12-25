package moe.ouom.neriplayer.core.player.hold

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], manifest = Config.NONE)
class PlaybackStorageMonitorTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val events = mutableListOf<StorageVolumeEvent>()
    private val monitor = PlaybackStorageMonitor(application, events::add)

    @Test
    fun `card broadcasts reach the player only while it listens`() {
        shadowOf(application).grantPermissions("${application.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        send(Intent.ACTION_MEDIA_EJECT)
        monitor.start()
        monitor.start()
        send(Intent.ACTION_MEDIA_EJECT)
        send(Intent.ACTION_MEDIA_MOUNTED)
        monitor.stop()
        monitor.stop()
        send(Intent.ACTION_MEDIA_EJECT)

        assertEquals(
            listOf(StorageVolumeEvent.Ejecting(CARD), StorageVolumeEvent.Mounted(CARD)),
            events
        )
    }

    @Test
    fun `every way a card can go away counts as leaving`() {
        listOf(
            Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_UNMOUNTED,
            Intent.ACTION_MEDIA_BAD_REMOVAL, Intent.ACTION_MEDIA_REMOVED
        ).forEach { action -> assertEquals(StorageVolumeEvent.Ejecting(CARD), storageVolumeEvent(action, CARD)) }
        assertNull(storageVolumeEvent(Intent.ACTION_MEDIA_CHECKING, CARD))
        assertNull(storageVolumeEvent(Intent.ACTION_MEDIA_EJECT, null))
        // 根目录会把所有歌都算进去
        assertNull(storageVolumeEvent(Intent.ACTION_MEDIA_EJECT, "/"))
    }

    private fun send(action: String) {
        application.sendBroadcast(Intent(action, Uri.parse("file://$CARD")))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private companion object {
        const val CARD = "/storage/1234-5678"
    }
}
