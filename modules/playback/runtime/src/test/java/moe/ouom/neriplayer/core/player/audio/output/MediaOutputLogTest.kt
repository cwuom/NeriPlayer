package moe.ouom.neriplayer.core.player.audio.output

import android.media.AudioDeviceInfo
import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class MediaOutputLogTest {
    private val manager = mock(AudioManager::class.java)

    @Test
    fun `a silent system volume can be told from a playing one`() {
        `when`(manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).thenReturn(15)
        `when`(manager.isStreamMute(AudioManager.STREAM_MUSIC)).thenReturn(true)
        val headset = mock(AudioDeviceInfo::class.java)
        `when`(headset.type).thenReturn(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        assertEquals("mediaVolume=0/15, muted=true, outputTypes=[8]", mediaOutputForLog({ manager }, listOf(headset)))

        `when`(manager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenReturn(7)
        `when`(manager.isStreamMute(AudioManager.STREAM_MUSIC)).thenReturn(false)
        assertEquals("mediaVolume=7/15, muted=false, outputTypes=unknown", mediaOutputForLog({ manager }, null))
    }

    @Test
    fun `an audio service that refuses to answer does not stop the playback`() {
        `when`(manager.getStreamVolume(AudioManager.STREAM_MUSIC)).thenThrow(SecurityException())
        assertEquals("mediaVolume=unknown, outputTypes=[]", mediaOutputForLog({ manager }, emptyList()))
        assertEquals("mediaVolume=unknown, outputTypes=unknown", mediaOutputForLog({ error("not ready") }, null))
    }
}
