package moe.ouom.neriplayer.core.mod.signal

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.mod.hook.ModSignal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class DeviceSignalsTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val signals = DeviceSignals(application)
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After
    fun tearDown() = scope.cancel()

    private fun receivers(action: String) = shadowOf(application).registeredReceivers.count { it.intentFilter.hasAction(action) }

    private fun send(action: String) {
        application.sendBroadcast(Intent(action).setPackage(application.packageName))
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test
    fun theVolumeIsReadAgainAfterEveryChange() {
        val changed = "android.media.VOLUME_CHANGED_ACTION"
        val audio = application.getSystemService(AudioManager::class.java)
        val told = mutableListOf<ModSignal>()
        val before = receivers(changed)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        val job = scope.launch { signals.volumes().collect(told::add) }
        assertEquals(before + 1, receivers(changed))
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
        send(changed)
        assertEquals(listOf(ModSignal.Volume(0), ModSignal.Volume(100)), told)
        job.cancel()
        assertEquals("nothing stays registered", before, receivers(changed))
    }

    @Test
    fun theSystemIsOnlyListenedToWhileSomebodyWantsIt() {
        val told = mutableListOf<ModSignal>()
        val before = receivers(Intent.ACTION_POWER_CONNECTED)
        val flow = signals.power()
        assertEquals("asking for the flow registers nothing", before, receivers(Intent.ACTION_POWER_CONNECTED))
        val job = scope.launch { flow.collect(told::add) }
        send(Intent.ACTION_POWER_CONNECTED)
        send(Intent.ACTION_POWER_DISCONNECTED)
        assertEquals(listOf(true, false), told.drop(1).map { (it as ModSignal.Power).charging })
        job.cancel()
        assertEquals(before, receivers(Intent.ACTION_POWER_CONNECTED))
    }
}
