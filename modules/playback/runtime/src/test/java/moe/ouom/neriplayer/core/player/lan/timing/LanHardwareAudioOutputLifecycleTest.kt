@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.timing

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanHardwareAudioOutputLifecycleTest {
    @Test fun heldPcmDiagnosticsPreserveTheFirstBufferAndItsStreamOffset() {
        val delegate = mock(AudioTrackAudioOutput::class.java)
        `when`(delegate.audioTrack).thenReturn(mock(AudioTrack::class.java))
        val config = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setBufferSize(4_096)
            .build()
        val input = LanPcmInputContext().apply {
            presentationTimeUs = 1_001_322_667
            streamOffsetUs = 1_000_000_000
            bufferPositionBytes = 16
            bufferRemainingBytes = 32
        }
        val clock = LanHardwareAudioClock()
        val output = LanHardwareAudioOutput(delegate, config, mock(AudioManager::class.java), clock, input)
        val firstMusic = ByteBuffer.allocateDirect(32).apply { position(8) }

        assertFalse(output.write(firstMusic, 1, 1_001_322_667))
        assertEquals(8, firstMusic.position())
        input.presentationTimeUs += 42_667
        input.bufferPositionBytes = 24
        assertFalse(output.write(firstMusic, 1, 1_001_322_667))
        val diagnostics = clock.prerollDiagnostics()
        assertTrue(diagnostics, "heldPcm=LanHeldPcmDiagnostics(outputId=1, sinkPresentationTimeUs=1001322667, streamOffsetUs=1000000000, mediaPositionUs=1322667," in diagnostics)
        assertTrue(diagnostics, "sinkBufferPositionBytes=16, sinkBufferRemainingBytes=32," in diagnostics)
        assertTrue(diagnostics, "outputPresentationTimeUs=1001322667, outputBufferPositionBytes=8, outputBufferRemainingBytes=24," in diagnostics)

        output.release()
    }

    @Test fun releasedOutputCannotAdvertiseHeldMusicToANewPreparation() {
        val delegate = mock(AudioTrackAudioOutput::class.java)
        `when`(delegate.audioTrack).thenReturn(mock(AudioTrack::class.java))
        val config = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setBufferSize(4_096)
            .build()
        val clock = LanHardwareAudioClock()
        val output = LanHardwareAudioOutput(delegate, config, mock(AudioManager::class.java), clock)
        val firstMusic = ByteBuffer.allocateDirect(8)

        assertFalse(output.write(firstMusic, 1, 0))
        assertEquals(0, firstMusic.position())
        assertTrue(output.hasHeldMusic())

        output.release()

        assertFalse(clock.armPreroll(1))
        assertFalse("released PCM must not make the next preparation ready", output.hasHeldMusic())
    }

    @Test fun theLastPauseOfAFinishedSongIsNotAnOutputLoss() {
        val clock = LanHardwareAudioClock()
        val output = runningOutput(clock)

        output.stop()
        output.pause()

        assertTrue(clock.prerollDiagnostics(), clock.prerollValid(1))
        output.release()
    }

    @Test fun pausingASongThatStillHasMusicToWriteIsAnOutputLoss() {
        val clock = LanHardwareAudioClock()
        val output = runningOutput(clock)

        output.pause()

        assertFalse(clock.prerollValid(1))
        assertTrue(clock.prerollDiagnostics(), "prerollFailure=audio-output-paused " in clock.prerollDiagnostics())
        assertTrue("the player knows why it paused", clock.prerollPausedByPlayer(1))
        output.release()
    }

    @Test fun anOutputThatDisappearsBeforeTheEndIsReportedIsStillALoss() {
        val losses = mapOf<String, (LanHardwareAudioOutput) -> Unit>(
            "audio-output-flushed" to { it.flush() },
            "output-released" to { it.release() }
        )
        for ((reason, lose) in losses) {
            val clock = LanHardwareAudioClock()
            val output = runningOutput(clock)
            output.stop()
            output.pause()

            lose(output)

            assertFalse(reason, clock.prerollValid(1))
            assertTrue(clock.prerollDiagnostics(), "prerollFailure=$reason " in clock.prerollDiagnostics())
            output.release()
        }
    }

    @Test fun aPauseThatFollowsARealLossIsNotTakenForTheCause() {
        val clock = LanHardwareAudioClock()
        val output = runningOutput(clock)
        clock.failPreroll(checkNotNull(clock.plan), "route-changed")

        output.pause()

        assertFalse(clock.prerollPausedByPlayer(1))
        assertTrue(clock.prerollDiagnostics(), "prerollFailure=route-changed " in clock.prerollDiagnostics())
        output.release()
    }

    private fun runningOutput(clock: LanHardwareAudioClock): LanHardwareAudioOutput {
        val delegate = mock(AudioTrackAudioOutput::class.java)
        `when`(delegate.audioTrack).thenReturn(mock(AudioTrack::class.java))
        val config = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setBufferSize(4_096)
            .build()
        val output = LanHardwareAudioOutput(delegate, config, mock(AudioManager::class.java), clock)
        assertTrue(clock.armPreroll(1))
        output.play()
        verify(delegate).play()
        assertTrue(clock.prerollDiagnostics(), clock.prerollValid(1))
        return output
    }
}
