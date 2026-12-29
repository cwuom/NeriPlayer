@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.usb.sink

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** The renderer keeps feeding a paused sink until the native queue is full. */
class UsbExclusiveAudioSinkPausedQueueTest {
    private val port = RingPort(capacityFrames = 2_048)
    private val listener = mock(AudioSink.Listener::class.java)

    @After
    fun resetUsbState() {
        PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
        UsbExclusiveAudioPathTracker.updateRequested(enabled = false)
        UsbExclusiveAudioPathTracker.clearForcedSystemFallback()
        UsbExclusiveAudioPathTracker.updateConfigured(usingNative = false, fallbackReason = null, inputFormat = "none")
        UsbExclusiveAudioPathTracker.updatePlaying(playing = false, usingNative = false)
    }

    @Test
    fun `a full queue keeps the position and every sample while paused`() {
        val sink = pausedNativeSink()
        assertTrue(sink.handleBuffer(pcm(FRAMES), START_US, 1))
        assertTrue(sink.handleBuffer(pcm(FRAMES), START_US + FRAMES_US, 1))
        val waiting = pcm(FRAMES)

        repeat(12) {
            assertFalse(sink.handleBuffer(waiting, START_US + 2 * FRAMES_US, 1))
            assertEquals(0, waiting.position())
            assertEquals(START_US, sink.getCurrentPositionUs(false))
        }
        assertEquals("nothing queued may be dropped", 2 * FRAMES, port.levelFrames)

        port.play(FRAMES)
        assertTrue(sink.handleBuffer(waiting, START_US + 2 * FRAMES_US, 1))
        assertEquals(START_US, sink.getCurrentPositionUs(false))
        verify(listener, times(1)).onPositionDiscontinuity()
    }

    @Test
    fun `paused time does not count as a stalled transport after resuming`() {
        val sink = pausedNativeSink()
        assertTrue(sink.handleBuffer(pcm(2 * FRAMES), START_US, 1))
        sink.observeBenignBackpressureForTest(1_000L, 8, 0, runningFullReport())

        assertFalse(sink.handleBuffer(pcm(FRAMES), START_US + 2 * FRAMES_US, 1))
        sink.play()
        sink.observeBenignBackpressureForTest(60_000L, 8, 0, runningFullReport())

        assertEquals(0, sink.backpressureRestartBudgetForTest.attempts)
        assertTrue(sink.isNativeOutputActive())
    }

    private fun pausedNativeSink(): UsbExclusiveAudioSink {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(null)
        val sink = UsbExclusiveAudioSink(
            context = context,
            fallbackSink = mock(AudioSink::class.java),
            observeSystemVolume = false,
            pcmWritePort = port,
            nativeUsbAudioDeviceAvailable = { true }
        )
        PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = false) }
        sink.configure(sinkConfig(pcmFormat()))
        sink.setListener(listener)
        PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = true) }
        sink.attachNativeOutputForTest(UsbExclusiveSessionController.state.value.handle + 1L)
        return sink
    }

    private fun pcm(frames: Int): ByteBuffer = ByteBuffer.allocateDirect(frames * FRAME_BYTES)

    private fun runningFullReport(): String =
        "source=player_pcm pcmLevel=8192/8192 pcmFreeBytes=0 " +
            "completedTransfers=4 inFlight=8 running=true transportFailed=false"

    private fun pcmFormat(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(SAMPLE_RATE)
        .setChannelCount(2)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .build()

    /** A paused native ring: it accepts frames until it is full and only [play] makes room again. */
    private class RingPort(private val capacityFrames: Int) : UsbExclusivePcmWritePort {
        var levelFrames = 0
            private set

        fun play(frames: Int) {
            levelFrames -= frames
        }

        override fun write(handle: Long, buffer: ByteBuffer, offset: Int, size: Int, volume: Float): Int {
            val accepted = minOf(size / FRAME_BYTES, capacityFrames - levelFrames)
            levelFrames += accepted
            return accepted * FRAME_BYTES
        }

        override fun drainInputEnd(handle: Long): Boolean = true

        override fun runtimeReport(handle: Long): String =
            "source=player_pcm rate=$SAMPLE_RATE channels=2 subslot=2 running=false paused=true " +
                "transportFailed=false inFlight=0 lastError=none " +
                "pcmLevel=${levelFrames * FRAME_BYTES}/${capacityFrames * FRAME_BYTES} pcmFreeBytes=${freeBytes(handle)}"

        override fun freeBytes(handle: Long): Long = (capacityFrames - levelFrames) * FRAME_BYTES.toLong()

        override fun refreshRuntime(handle: Long) = Unit

        override fun outputFormat(): String = "rate=$SAMPLE_RATE channels=2 bits=16 subslot=2"

        override fun elapsedRealtimeMs(): Long = 0L

        override fun mayParkCurrentThread(): Boolean = false

        override fun parkNanos(nanos: Long) = Unit
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val FRAME_BYTES = 4
        const val FRAMES = 1_024
        const val START_US = 9_706_000L
        const val FRAMES_US = FRAMES * 1_000_000L / SAMPLE_RATE
    }
}
