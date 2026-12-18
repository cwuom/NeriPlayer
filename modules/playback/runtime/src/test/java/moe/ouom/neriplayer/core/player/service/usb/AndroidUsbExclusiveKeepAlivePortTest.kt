package moe.ouom.neriplayer.core.player.service.usb

import android.content.Context
import moe.ouom.neriplayer.core.player.service.PlaybackServicePlayerHost
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class AndroidUsbExclusiveKeepAlivePortTest {
    @Test
    fun `detached service rejects both foreground promotion paths`() {
        val host = mock(UsbExclusiveKeepAliveServiceHost::class.java)
        val port = AndroidUsbExclusiveKeepAlivePort(
            mock(Context::class.java), host, mock(PlaybackServicePlayerHost::class.java)
        )
        `when`(host.ensureForeground()).thenThrow(IllegalStateException("detached"))
        `when`(host.reassertForeground("tick")).thenThrow(SecurityException("denied"))
        assertFalse(port.ensureForeground())
        assertFalse(port.reassertForeground("tick"))
    }

    @Test
    fun `verified foreground ticks do not request notification redraws and lost foreground is retried`() {
        val host = mock(UsbExclusiveKeepAliveServiceHost::class.java)
        val port = AndroidUsbExclusiveKeepAlivePort(
            mock(Context::class.java), host, mock(PlaybackServicePlayerHost::class.java)
        )
        `when`(host.foregroundStarted()).thenReturn(true)
        repeat(60) { assertTrue(port.ensureForeground()) }
        verify(host, never()).ensureForeground()

        `when`(host.foregroundStarted()).thenReturn(false)
        `when`(host.ensureForeground()).thenReturn(false, true)
        assertFalse(port.ensureForeground())
        assertTrue(port.ensureForeground())
        verify(host, times(2)).ensureForeground()
    }
}
