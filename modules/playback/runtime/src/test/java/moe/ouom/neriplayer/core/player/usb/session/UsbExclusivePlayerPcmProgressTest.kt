package moe.ouom.neriplayer.core.player.usb.session

import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbExclusivePlayerPcmProgressTest {
    private val live = UsbExclusiveNativeState(opened = true, source = "player_pcm", handle = 5L)

    @Test
    fun `progress from the writer lands on the live session`() {
        val state = MutableStateFlow(live)

        state.publishPlayerPcmProgress(5L) { it.copy(completedAudioFrames = 480L) }

        assertEquals(480L, state.value.completedAudioFrames)
    }

    @Test
    fun `a session stopped while the write was in flight is not written back as open`() {
        val stopped = UsbExclusiveNativeState(lastError = "usb_device_detached")
        val state = MutableStateFlow(stopped)

        state.publishPlayerPcmProgress(5L) { live.copy(completedAudioFrames = 480L) }

        assertEquals(stopped, state.value)
    }

    @Test
    fun `progress for an old handle leaves a reopened session alone`() {
        val reopened = live.copy(handle = 6L, completedAudioFrames = 12L)
        val state = MutableStateFlow(reopened)

        state.publishPlayerPcmProgress(5L) { it.copy(completedAudioFrames = 480L) }

        assertEquals(reopened, state.value)
    }
}
