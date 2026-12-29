package moe.ouom.neriplayer.core.player.audio.route

import android.media.AudioDeviceInfo
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AudioDeviceRoutePolicyTest {
    private val playing = AudioDeviceRouteSnapshot(
        initialized = true,
        isPlaying = true,
        playWhenReady = true,
        resumeRequested = true,
        usbExclusiveEnabled = false,
        allowMixedPlayback = false,
        stopOnBluetoothDisconnect = true,
        listenTogetherActive = false,
        listenTogetherController = false,
        interruptedUsbPlayback = false
    )

    @Test
    fun `immediate wired loss requires active system playback and a speaker destination`() {
        val wired = AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        val usb = AudioDeviceInfo.TYPE_USB_DEVICE
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertTrue(pausesForImmediateOutputDisconnect(playing, wired, speaker))
        assertTrue(pausesForImmediateOutputDisconnect(playing, wired, null))
        assertFalse(pausesForImmediateOutputDisconnect(playing, null, speaker))
        assertFalse(pausesForImmediateOutputDisconnect(playing, speaker, null))
        assertFalse(pausesForImmediateOutputDisconnect(
            playing.copy(isPlaying = false, playWhenReady = false, resumeRequested = false), wired, speaker
        ))
        assertFalse(pausesForImmediateOutputDisconnect(playing.copy(usbExclusiveEnabled = true), usb, speaker))
        assertFalse(pausesForImmediateOutputDisconnect(playing, wired, usb))
    }

    @Test
    fun `USB route jitter distinguishes topology and physical identity`() {
        val usb = AudioDevice("DAC", AudioDeviceInfo.TYPE_USB_DEVICE)
        val otherUsb = usb.copy(name = "replacement")
        val speaker = AudioDevice("speaker", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val state = playing.copy(usbExclusiveEnabled = true)
        assertFalse(treatsAsUsbRouteJitter(playing, usb, otherUsb))
        assertFalse(treatsAsUsbRouteJitter(state, speaker, speaker))
        assertFalse(treatsAsUsbRouteJitter(state, usb, usb))
        assertTrue(treatsAsUsbRouteJitter(state, usb, otherUsb))
        assertTrue(treatsAsUsbRouteJitter(state, usb, speaker))
        assertTrue(treatsAsUsbRouteJitter(state, speaker, usb))
        assertFalse(treatsAsUsbRouteJitter(state, null, speaker))
    }

    @Test
    fun `Bluetooth confirmation only applies to an active disconnect`() {
        val bluetooth = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertTrue(pausesForBluetoothDisconnect(playing, bluetooth, speaker))
        assertTrue(pausesForBluetoothDisconnect(playing, bluetooth, null))
        assertFalse(pausesForBluetoothDisconnect(playing.copy(stopOnBluetoothDisconnect = false), bluetooth, speaker))
        assertFalse(pausesForBluetoothDisconnect(
            playing.copy(isPlaying = false, playWhenReady = false, resumeRequested = false), bluetooth, speaker
        ))
        assertFalse(pausesForBluetoothDisconnect(playing, null, speaker))
        assertFalse(pausesForBluetoothDisconnect(playing, speaker, null))
        assertFalse(pausesForBluetoothDisconnect(playing, bluetooth, bluetooth))
    }

    @Test
    fun `a playlist still loading is dropped by the same losses that pause a playing song`() {
        val idle = playing.copy(isPlaying = false, playWhenReady = false, resumeRequested = false)
        val wired = AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        val bluetooth = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertTrue(dropsWaitingPlaybackOnDisconnect(idle, wired, speaker))
        assertTrue(dropsWaitingPlaybackOnDisconnect(idle, bluetooth, speaker))
        assertFalse("the music may go on from the speaker", dropsWaitingPlaybackOnDisconnect(
            idle.copy(stopOnBluetoothDisconnect = false), bluetooth, speaker
        ))
        assertFalse("changed to other headphones", dropsWaitingPlaybackOnDisconnect(idle, wired, bluetooth))
        assertFalse("pausing drops it itself", dropsWaitingPlaybackOnDisconnect(playing, wired, speaker))
    }

    @Test
    fun `disconnect protection remains active while buffering or resolving the next track`() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val buffering = playing.copy(isPlaying = false, resumeRequested = false)
        val resolving = playing.copy(isPlaying = false, playWhenReady = false)

        for (state in listOf(buffering, resolving)) {
            assertTrue(pausesForImmediateOutputDisconnect(state, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, speaker))
            assertTrue(pausesForBluetoothDisconnect(state, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, speaker))
        }
    }

    @Test
    fun `output selection prefers exclusive USB then Bluetooth then wired`() {
        val usb = output(AudioDeviceInfo.TYPE_USB_DEVICE)
        val bluetooth = output(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val wired = output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val speaker = output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val devices = arrayOf(speaker, wired, bluetooth, usb)
        assertEquals(usb, preferredOutputDevice(devices, true))
        assertEquals(bluetooth, preferredOutputDevice(devices, false))
        assertEquals(wired, preferredOutputDevice(arrayOf(speaker, wired, usb), false))
        assertNull(preferredOutputDevice(arrayOf(speaker), true))
        assertNull(preferredOutputDevice(emptyArray(), false))
    }

    @Test
    fun `media routing beats a Bluetooth connection and detects mirrored speaker output`() {
        val usb = output(AudioDeviceInfo.TYPE_USB_DEVICE)
        val bt = output(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val wired = output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val speaker = output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val connected = arrayOf(speaker, wired, bt, usb)
        assertEquals(wired, preferredOutputDevice(connected, false, listOf(wired)))
        assertEquals(bt, preferredOutputDevice(connected, false, listOf(bt)))
        assertEquals(usb, preferredOutputDevice(connected, true, listOf(wired)))
        assertNull(preferredOutputDevice(connected, false, listOf(speaker)))
        assertNull(preferredOutputDevice(connected, false, listOf(bt, speaker)))
        assertNull(preferredOutputDevice(connected, false, listOf(speaker, wired)))
        assertNull(preferredOutputDevice(connected, false, listOf(output(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))))
    }

    @Test
    fun `an external media route is not a speaker unless playback is mirrored`() {
        val wired = output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val speaker = output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val sco = output(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        for (type in listOf(
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_DOCK
        )) {
            val external = output(type)
            val result = preferredOutputDevice(arrayOf(wired), false, listOf(sco, external))
            assertEquals(external, result)
            assertFalse(pausesForImmediateOutputDisconnect(playing, wired.type, result?.type))
            assertNull(preferredOutputDevice(arrayOf(wired), false, listOf(external, speaker)))
        }
        assertNull(preferredOutputDevice(emptyArray(), false, listOf(output(AudioDeviceInfo.TYPE_FM))))
    }

    @Test
    fun `call audio cannot mask the media route during Bluetooth reconnects`() {
        val sco = output(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        val a2dp = output(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val hearingAid = output(AudioDeviceInfo.TYPE_HEARING_AID)
        val wired = output(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val speaker = output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)

        assertEquals(a2dp, preferredOutputDevice(arrayOf(speaker, sco, a2dp), false))
        assertEquals(hearingAid, preferredOutputDevice(arrayOf(sco, hearingAid), false))
        assertEquals(wired, preferredOutputDevice(arrayOf(sco, wired), false))
        assertNull(preferredOutputDevice(arrayOf(speaker, sco), false))
    }

    @Test
    fun `USB interruption resumes only on an exclusive USB route with playback intent`() {
        val state = playing.copy(usbExclusiveEnabled = true, interruptedUsbPlayback = true)
        val usb = AudioDeviceInfo.TYPE_USB_DEVICE
        assertTrue(state.canResumeInterruptedUsb(usb))
        assertFalse(state.copy(usbExclusiveEnabled = false).canResumeInterruptedUsb(usb))
        assertFalse(state.copy(allowMixedPlayback = true).canResumeInterruptedUsb(usb))
        assertFalse(state.copy(interruptedUsbPlayback = false).canResumeInterruptedUsb(usb))
        assertFalse(state.copy(resumeRequested = false).canResumeInterruptedUsb(usb))
        assertFalse(state.canResumeInterruptedUsb(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(state.playbackActiveForNoisyRoute())
        assertTrue(state.copy(isPlaying = false).playbackActiveForNoisyRoute())
        assertTrue(state.copy(isPlaying = false, playWhenReady = false).playbackActiveForNoisyRoute())
        assertFalse(state.copy(isPlaying = false, playWhenReady = false, resumeRequested = false)
            .playbackActiveForNoisyRoute())
        assertTrue(shouldIgnoreUsbSystemNoisyRoute(state, usb))
        assertFalse(shouldIgnoreUsbSystemNoisyRoute(state, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(shouldIgnoreUsbSystemNoisyRoute(state, null))
        assertFalse(shouldIgnoreUsbSystemNoisyRoute(playing, usb))
    }

    @Test
    fun `native ownership requires exclusive USB and an active player PCM session`() {
        val state = playing.copy(usbExclusiveEnabled = true)
        val native = UsbExclusiveNativeState(opened = true, source = "player_pcm")
        assertTrue(state.nativeOwnsUsbRoute(native))
        assertTrue(state.nativeOwnsUsbRoute(native.copy(opened = false, transitioning = true)))
        assertFalse(state.nativeOwnsUsbRoute(native.copy(opened = false)))
        assertFalse(state.nativeOwnsUsbRoute(native.copy(source = "tone")))
        assertFalse(playing.nativeOwnsUsbRoute(native))
        assertTrue(shouldReconfigureUsbPolicy(state, true))
        assertFalse(shouldReconfigureUsbPolicy(state, false))
        assertFalse(shouldReconfigureUsbPolicy(playing, true))
    }

    @Test
    fun `unreadable devices do not displace remaining outputs or conceal a mirrored speaker`() {
        val stale = mock(AudioDeviceInfo::class.java)
        `when`(stale.type).thenThrow(IllegalStateException("detached"))
        val speaker = output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val wired = output(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        val devices = arrayOf(stale, wired)
        assertEquals(wired, preferredOutputDevice(devices, true))
        assertEquals(wired, preferredOutputDevice(devices, false, listOf(stale, wired)))
        assertNull(preferredOutputDevice(devices, false, listOf(stale, wired, speaker)))
    }

    private fun output(type: Int): AudioDeviceInfo = mock(AudioDeviceInfo::class.java).also {
        `when`(it.type).thenReturn(type)
    }
}
