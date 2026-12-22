package moe.ouom.neriplayer.core.player.service.lifecycle

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
class ScreenInteractiveMonitorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `screen actions map to interactive state`() {
        assertEquals(true, screenInteractiveForAction(Intent.ACTION_SCREEN_ON))
        assertEquals(false, screenInteractiveForAction(Intent.ACTION_SCREEN_OFF))
        assertNull(screenInteractiveForAction(Intent.ACTION_USER_PRESENT))
        assertNull(screenInteractiveForAction(null))
    }

    @Test
    fun `monitor reports the current state and broadcasts until stopped`() {
        val states = mutableListOf<Boolean>()
        val monitor = ScreenInteractiveMonitor(context) { states += it }

        monitor.start()
        monitor.start()
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        ShadowLooper.idleMainLooper()
        monitor.stop()
        monitor.stop()
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(true, false, true), states)
    }

    @Test
    fun `waiting for the screen ends when it turns on or nobody watches it any more`() = runTest {
        val monitor = ScreenInteractiveMonitor(context) {}
        monitor.start()
        ScreenInteractiveMonitor.awaitInteractive()

        for (turnOn in listOf<() -> Unit>({ context.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON)) }, monitor::stop)) {
            context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            ShadowLooper.idleMainLooper()
            val waiting = launch { ScreenInteractiveMonitor.awaitInteractive() }
            testScheduler.advanceUntilIdle()
            assertFalse(waiting.isCompleted)

            turnOn()
            ShadowLooper.idleMainLooper()
            testScheduler.advanceUntilIdle()
            assertTrue(waiting.isCompleted)
        }
    }
}
