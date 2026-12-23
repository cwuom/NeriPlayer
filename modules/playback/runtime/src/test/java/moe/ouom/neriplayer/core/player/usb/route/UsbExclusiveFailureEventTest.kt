package moe.ouom.neriplayer.core.player.usb.route

import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbExclusiveFailureEventTest {
    @Test
    fun `continue option needs playback that was interrupted`() {
        assertEquals(
            PlayerEvent.UsbExclusivePlaybackBlocked("no device"),
            usbExclusiveFailureEvent("no device", playbackInterrupted = true)
        )
        assertEquals(
            PlayerEvent.ShowError("no device"),
            usbExclusiveFailureEvent("no device", playbackInterrupted = false)
        )
    }
}
