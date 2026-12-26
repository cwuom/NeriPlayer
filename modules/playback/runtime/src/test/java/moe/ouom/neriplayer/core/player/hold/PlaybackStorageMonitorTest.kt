package moe.ouom.neriplayer.core.player.hold

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Looper
import android.os.Process
import android.os.storage.StorageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], manifest = Config.NONE)
class PlaybackStorageMonitorTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val storage = application.getSystemService(StorageManager::class.java)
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

    @Test
    fun `an eject broadcast that arrives after the card is back does not stop the song again`() {
        shadowOf(application).grantPermissions("${application.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        monitor.start()

        showCard(Environment.MEDIA_MOUNTED)
        send(Intent.ACTION_MEDIA_EJECT)
        assertTrue(events.isEmpty())

        showCard(Environment.MEDIA_EJECTING)
        send(Intent.ACTION_MEDIA_EJECT)
        assertEquals(listOf(StorageVolumeEvent.Ejecting(CARD)), events)
    }

    /** 应用在后台时广播来得太晚，系统会先结束占着文件的应用 */
    @Test
    @Config(sdk = [30, 36])
    fun `the card reaches the player without waiting for a broadcast`() {
        monitor.start()

        changeCardTo(Environment.MEDIA_EJECTING)
        changeCardTo(Environment.MEDIA_CHECKING)
        changeCardTo(Environment.MEDIA_MOUNTED)
        assertEquals(listOf(StorageVolumeEvent.Ejecting(CARD), StorageVolumeEvent.Mounted(CARD)), events)

        monitor.stop()
        changeCardTo(Environment.MEDIA_EJECTING)
        assertEquals(2, events.size)
    }

    @Test
    fun `a volume state counts only for cards the system can name`() {
        listOf(
            Environment.MEDIA_EJECTING, Environment.MEDIA_UNMOUNTED,
            Environment.MEDIA_BAD_REMOVAL, Environment.MEDIA_REMOVED
        ).forEach { state -> assertEquals(StorageVolumeEvent.Ejecting(CARD), storageVolumeStateEvent(state, UUID)) }
        assertEquals(StorageVolumeEvent.Mounted(CARD), storageVolumeStateEvent(Environment.MEDIA_MOUNTED_READ_ONLY, UUID))
        assertNull(storageVolumeStateEvent(Environment.MEDIA_CHECKING, UUID))
        assertNull(storageVolumeStateEvent(null, UUID))
        assertNull(storageVolumeStateEvent(Environment.MEDIA_EJECTING, null))
    }

    private fun showCard(state: String) {
        val volume = StorageVolumeBuilder("public:7,81", File(CARD), "Card", Process.myUserHandle(), state)
            .setFsUuid(UUID)
            .build()
        shadowOf(storage).resetStorageVolumeList()
        shadowOf(storage).addStorageVolume(volume)
    }

    /** 和系统一样，经登记好的监听器通知状态变化 */
    private fun changeCardTo(state: String) {
        showCard(state)
        ReflectionHelpers.getField<List<Any>>(storage, "mDelegates").toList().forEach { listener ->
            ReflectionHelpers.callInstanceMethod<Unit>(
                listener, "onStorageStateChanged",
                ClassParameter.from(String::class.java, File(CARD).path),
                ClassParameter.from(String::class.java, null),
                ClassParameter.from(String::class.java, state)
            )
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun send(action: String) {
        application.sendBroadcast(Intent(action, Uri.parse("file://$CARD")))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private companion object {
        const val UUID = "1234-5678"
        const val CARD = "/storage/$UUID"
    }
}
