package moe.ouom.neriplayer.core.player.service

import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.BadParcelableException
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Answers
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], manifest = Config.NONE)
class AudioPlayerServiceUsbDeviceTest {
    @Test
    fun unreadableDetachExtraIsHandledLikeAMissingDevice() {
        val event = Mockito.mock(Intent::class.java) { call ->
            if (call.method.name == "getParcelableExtra") throw BadParcelableException("unavailable")
            Answers.RETURNS_DEFAULTS.answer(call)
        }
        assertNull(event.usbDeviceExtra())
    }

    @Test
    fun retrievingTheDeviceDoesNotDependOnAReadableDescriptor() {
        val detached = Mockito.mock(UsbDevice::class.java)
        Mockito.`when`(detached.deviceId).thenThrow(IllegalStateException("detached"))
        val event = Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, detached)
        assertSame(detached, event.usbDeviceExtra())
        Mockito.verifyNoInteractions(detached)
    }
}
