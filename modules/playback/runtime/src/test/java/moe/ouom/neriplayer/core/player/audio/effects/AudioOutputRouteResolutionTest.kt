package moe.ouom.neriplayer.core.player.audio.effects

import android.media.AudioDeviceInfo
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioOutputRouteResolutionTest {
    @Test
    fun `system routing result wins over connected devices`() {
        assertEquals(
            AudioOutputRoute.SPEAKER,
            resolveAudioOutputRoute(
                routedTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                connectedTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            )
        )
        assertEquals(
            AudioOutputRoute.USB,
            resolveAudioOutputRoute(listOf(AudioDeviceInfo.TYPE_USB_HEADSET), emptyList())
        )
    }

    @Test
    fun `connected devices follow media routing priority`() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        assertEquals(AudioOutputRoute.SPEAKER, resolveAudioOutputRoute(emptyList(), listOf(speaker)))
        assertEquals(
            AudioOutputRoute.WIRED,
            resolveAudioOutputRoute(emptyList(), listOf(speaker, AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        )
        assertEquals(
            AudioOutputRoute.BLUETOOTH,
            resolveAudioOutputRoute(
                emptyList(),
                listOf(speaker, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            )
        )
        assertEquals(
            AudioOutputRoute.USB,
            resolveAudioOutputRoute(emptyList(), listOf(speaker, AudioDeviceInfo.TYPE_USB_DEVICE))
        )
        assertEquals(AudioOutputRoute.HDMI, resolveAudioOutputRoute(emptyList(), listOf(AudioDeviceInfo.TYPE_HDMI)))
        assertEquals(AudioOutputRoute.OTHER, resolveAudioOutputRoute(emptyList(), listOf(AudioDeviceInfo.TYPE_DOCK)))
    }

    @Test
    fun `always-attached fm output does not hide the built-in speaker`() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val fm = AudioDeviceInfo.TYPE_FM
        assertEquals(AudioOutputRoute.SPEAKER, resolveAudioOutputRoute(emptyList(), listOf(speaker, fm)))
        assertEquals(AudioOutputRoute.SPEAKER, resolveAudioOutputRoute(listOf(fm, speaker), listOf(speaker, fm)))
        assertEquals(
            AudioOutputRoute.WIRED,
            resolveAudioOutputRoute(emptyList(), listOf(speaker, fm, AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        )
        assertEquals(AudioOutputRoute.OTHER, resolveAudioOutputRoute(listOf(fm), listOf(speaker, fm)))
    }

    @Test
    fun `unknown device types are ignored`() {
        assertEquals(
            AudioOutputRoute.SPEAKER,
            resolveAudioOutputRoute(listOf(AudioDeviceInfo.TYPE_TELEPHONY), listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        )
    }
}
