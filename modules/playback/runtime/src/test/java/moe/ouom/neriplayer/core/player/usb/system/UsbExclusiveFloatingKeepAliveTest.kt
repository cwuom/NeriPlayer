package moe.ouom.neriplayer.core.player.usb.system

import android.content.Context
import android.os.Looper
import android.view.WindowManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class UsbExclusiveFloatingKeepAliveTest {
    private val floating = UsbExclusiveFloatingKeepAlive
    private val context = mock(Context::class.java).also { `when`(it.applicationContext).thenReturn(it) }

    @After
    fun close() {
        floating.hide("cleanup")
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun restrictedWindowManagerCannotCrashTheMainThread() {
        `when`(context.getSystemService(WindowManager::class.java)).thenThrow(SecurityException())
        floating.update(context, true, "restricted")
        assertFalse(floating.isShowing())
    }

    @Test
    fun queuedAttachCannotResurrectTheWindowAfterServiceTeardown() {
        val thread = Thread { floating.update(context, true, "queued") }
        thread.start()
        thread.join()
        floating.hide("destroy")
        shadowOf(Looper.getMainLooper()).idle()
        verify(context, never()).getSystemService(WindowManager::class.java)
        assertFalse(floating.isShowing())
    }
}
