@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.timing

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanLivePcmOutputTest {
    @Test fun unsignedEightBitOutputCannotOpenPrerollOrLiveSilence() {
        val delegate = mock(AudioTrackAudioOutput::class.java)
        `when`(delegate.audioTrack).thenReturn(mock(AudioTrack::class.java))
        val config = AudioOutputProvider.OutputConfig.Builder().setEncoding(C.ENCODING_PCM_8BIT)
            .setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setBufferSize(4_096).build()
        val clock = LanHardwareAudioClock()
        val output = LanHardwareAudioOutput(delegate, config, mock(AudioManager::class.java), clock)
        try {
            assertTrue(clock.armPreroll(1))
            val music = ByteBuffer.allocateDirect(100).order(ByteOrder.nativeOrder())
            assertFalse(output.write(music, 1, 0))
            clock.enableLiveNudge(1, 0)

            assertEquals(0, music.position())
            assertFalse(clock.prerollValid(1))
            assertFalse(clock.liveNudgeSupported(1, SystemClock.elapsedRealtime().toDouble()))
            verify(delegate, never()).write(any(ByteBuffer::class.java), anyInt(), anyLong())
            verify(delegate, never()).play()
        } finally { output.release() }
    }

    @Test fun advancingDropsRealPcmWithoutCountingItAsHardwareOutput() {
        val fixture = Fixture()
        try {
            assertTrue(fixture.clock.requestLiveNudge(1, 20, fixture.now))
            val music = music(2_000)
            assertTrue(fixture.output.write(music, 1, 0))

            assertEquals(4_000, music.position())
            assertEquals(960.toShort(), ByteBuffer.wrap(fixture.writes.single()).order(ByteOrder.nativeOrder()).short)
            assertEquals((38_400 + 1_040) * 2L, fixture.queuedBytes())
            assertEquals(220_000L, fixture.output.getPositionUs())
            assertTrue(fixture.clock.prerollDiagnostics(), "netFrames=960, targetFrames=960" in fixture.clock.prerollDiagnostics())
        } finally { fixture.output.release() }
    }

    @Test fun returningToZeroWritesOnlyTwentyMillisecondsOfSilenceAcrossPartialWrites() {
        val fixture = Fixture()
        try {
            fixture.clock.requestLiveNudge(1, 20, fixture.now)
            assertTrue(fixture.output.write(music(2_000), 1, 0))
            fixture.writes.clear()
            fixture.limit = 480
            fixture.clock.requestLiveNudge(1, 0, fixture.now)
            val music = music(1_000, 3_000)
            repeat(3) {
                assertFalse(fixture.output.write(music, 1, 0))
                assertEquals(0, music.position())
            }
            var calls = 3
            while (music.hasRemaining() && calls++ < 20) fixture.output.write(music, 1, 0)

            assertFalse(music.hasRemaining())
            val silence = fixture.writes.take(4)
            assertEquals(1_920, silence.sumOf { it.size })
            assertTrue(silence.all { bytes -> bytes.all { it == 0.toByte() } })
            assertEquals(1_920 + 2_000, fixture.writes.sumOf { it.size })
            assertEquals((38_400 + 1_040 + 960 + 1_000) * 2L, fixture.queuedBytes())
            assertTrue(fixture.clock.prerollDiagnostics(), "netFrames=0, targetFrames=0" in fixture.clock.prerollDiagnostics())
        } finally { fixture.output.release() }
    }

    @Test fun aReplacedUnwrittenTargetDoesNotDropOrInsertAnyMusic() {
        val fixture = Fixture()
        try {
            fixture.clock.requestLiveNudge(1, 20, fixture.now)
            fixture.clock.requestLiveNudge(1, 40, fixture.now)
            fixture.clock.requestLiveNudge(1, 0, fixture.now)
            assertTrue(fixture.output.write(music(1_000), 1, 0))

            assertEquals(2_000, fixture.writes.sumOf { it.size })
            assertEquals(0.toShort(), ByteBuffer.wrap(fixture.writes.single()).order(ByteOrder.nativeOrder()).short)
            assertEquals((38_400 + 1_000) * 2L, fixture.queuedBytes())
        } finally { fixture.output.release() }
    }

    @Test fun droppingTheRemainingBufferCannotKeepEndOfStreamPending() {
        val fixture = Fixture()
        try {
            fixture.clock.requestLiveNudge(1, 20, fixture.now)
            assertTrue(fixture.output.write(music(960), 1, 0))

            assertFalse(fixture.output.hasHeldMusic())
            assertTrue(fixture.writes.isEmpty())
            assertEquals(38_400 * 2L, fixture.queuedBytes())
        } finally { fixture.output.release() }
    }

    @Test fun editsWaitForAnAlignedFrameAfterASingleBytePartialWrite() {
        val fixture = Fixture()
        try {
            fixture.limit = 1
            val music = music(1_000)
            assertFalse(fixture.output.write(music, 1, 0))
            fixture.clock.requestLiveNudge(1, 20, fixture.now)
            var calls = 1
            while (music.hasRemaining() && calls++ < 200) fixture.output.write(music, 1, 0)

            assertFalse(music.hasRemaining())
            val actual = fixture.writes.flatMap { it.toList() }.toByteArray()
            val samples = ByteBuffer.wrap(actual).order(ByteOrder.nativeOrder())
            assertEquals(0.toShort(), samples.short)
            assertEquals(961.toShort(), samples.short)
            assertEquals(80, actual.size)
            assertEquals((38_400 + 40) * 2L, fixture.queuedBytes())
        } finally { fixture.output.release() }
    }

    private fun music(frames: Int, first: Int = 0): ByteBuffer =
        ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder()).apply {
            repeat(frames) { putShort((first + it).toShort()) }
            flip()
        }

    private class Fixture {
        val clock = LanHardwareAudioClock()
        val writes = mutableListOf<ByteArray>()
        var limit = Int.MAX_VALUE
        val output: LanHardwareAudioOutput
        val now: Double

        init {
            ShadowSystemClock.advanceBy(Duration.ofMillis(1_200))
            now = SystemClock.elapsedRealtime().toDouble()
            val delegate = mock(AudioTrackAudioOutput::class.java)
            val track = mock(AudioTrack::class.java)
            `when`(delegate.audioTrack).thenReturn(track)
            `when`(delegate.getPositionUs()).thenReturn(800_000)
            `when`(track.playbackHeadPosition).thenReturn(28_800)
            doAnswer { call ->
                val buffer = call.getArgument<ByteBuffer>(0)
                val size = minOf(buffer.remaining(), limit)
                val bytes = ByteArray(size)
                buffer.get(bytes)
                writes += bytes
                !buffer.hasRemaining()
            }.`when`(delegate).write(any(ByteBuffer::class.java), anyInt(), anyLong())
            val config = AudioOutputProvider.OutputConfig.Builder().setEncoding(C.ENCODING_PCM_16BIT)
                .setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setBufferSize(4_096).build()
            output = LanHardwareAudioOutput(delegate, config, mock(AudioManager::class.java), clock)
            assertTrue(clock.armPreroll(1))
            val ticket = checkNotNull(clock.plan)
            clock.observedSilentMediaPosition(ticket.outputId, 0, 0, 0)
            checkNotNull(clock.freezePrerollMediaAnchor(1, 0))
            repeat(5) { index ->
                val frame = index * 6_000L
                clock.sampledPreroll(ticket, LanPrerollStamp(frame, now - 600 + index * 125, 3, 48_000), frame + 9_600)
            }
            assertTrue(clock.requestPrerollCommit(1, now, now - 100))
            clock.appliedPrerollCommit(ticket, 28_800)
            clock.wroteMusic(ticket, 4)
            clock.openedLivePcmOutput(ticket.outputId)
            clock.enableLiveNudge(1, 0)
            clock.diagnosedPreroll(ticket, LanPrerollOutputDiagnostics(now, 28_800, 38_400, 0, 10.0, 10.0))
            val frames = LanPrerollFramePlan(48_000).apply {
                recordSilence(28_800)
                check(commit(24_000, now - 100, now, now - 100))
            }
            set("prerollTicket", ticket)
            set("preroll", frames)
            set("queuedBytes", 38_400 * 2L)
        }

        fun queuedBytes(): Long = LanHardwareAudioOutput::class.java.getDeclaredField("queuedBytes")
            .apply { isAccessible = true }.getLong(output)

        private fun set(name: String, value: Any) {
            LanHardwareAudioOutput::class.java.getDeclaredField(name).apply { isAccessible = true }.set(output, value)
        }
    }
}
