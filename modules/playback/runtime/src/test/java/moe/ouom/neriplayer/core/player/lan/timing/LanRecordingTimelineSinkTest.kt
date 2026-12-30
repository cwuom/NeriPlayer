@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.timing

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.google.common.primitives.ImmutableIntArray
import java.nio.ByteBuffer
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanRecordingTimelineSinkTest {
    private class Received : ForwardingAudioSink(mock(AudioSink::class.java)) {
        val timesUs = mutableListOf<Long>()
        var config: AudioSink.AudioSinkConfig? = null
        val format get() = config?.format
        var isFull = false

        override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) { config = audioSinkConfig }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            timesUs += presentationTimeUs
            return !isFull
        }
        override fun flush() = Unit
    }

    private val received = Received()
    private val sink = LanRecordingTimelineSink(received)
    private val block = ByteBuffer.allocateDirect(4_096)

    private fun pcm(delay: Int, padding: Int = 0, rate: Int = 48_000): Format =
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelCount(2).setEncoderDelay(delay).setEncoderPadding(padding).build()

    @Test fun theStatedLeadMovesTheTimeInsteadOfBeingCut() {
        sink.configure(sinkConfig(pcm(delay = 1_024, padding = 500)))

        assertEquals(0, received.format?.encoderDelay)
        // 结尾多出来的仍由 Media3 裁掉
        assertEquals(500, received.format?.encoderPadding)
        assertTrue(sink.handleBuffer(block, 0, 1))
        // 直接跳转以后也一样，不会只有新开时才对
        sink.flush()
        assertTrue(sink.handleBuffer(block, 33_300_000, 1))
        assertEquals(listOf(-21_333L, 33_278_667L), received.timesUs)
    }

    /** 12 kHz 的语音 AAC 空白有 176 毫秒，提前这么多就拿不到起播位置，整个房间会等到超时 */
    @Test fun aRecordingWithAVeryLongLeadStillStarts() {
        sink.configure(sinkConfig(pcm(delay = 2_112, padding = 500, rate = 12_000)))
        assertTrue(sink.handleBuffer(block, 60_000_000, 1))

        assertNotNull(LanPrerollMediaAnchor.create(60_000_000, received.timesUs.single()))
        assertEquals("the lead is cut as before", 2_112, received.format?.encoderDelay)
        assertEquals(500, received.format?.encoderPadding)
    }

    @Test fun theLongestLeadThatIsMovedCanStillStart() {
        sink.configure(sinkConfig(pcm(delay = 7_200)))
        assertTrue(sink.handleBuffer(block, 60_000_000, 1))

        assertEquals(0, received.format?.encoderDelay)
        assertEquals(listOf(59_850_000L), received.timesUs)
        assertNotNull(LanPrerollMediaAnchor.create(60_000_000, received.timesUs.single()))
    }

    @Test fun everythingElseInTheConfigurationIsPassedOn() {
        val timeline = SinglePeriodTimeline(1_000_000, true, false, false, null, MediaItem.EMPTY)
        val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        val channels = ImmutableIntArray.of(1, 0)

        sink.configure(
            AudioSink.AudioSinkConfig.Builder(pcm(delay = 1_024)).setPreferredBufferSizeOverride(7_680)
                .setOutputChannelMapping(channels).setTimeline(timeline).setMediaPeriodId(period).build()
        )

        val passed = checkNotNull(received.config)
        assertEquals(7_680, passed.preferredBufferSizeOverride)
        assertEquals(channels, passed.outputChannelMapping)
        assertSame(timeline, passed.timeline)
        assertEquals(period, passed.mediaPeriodId)
    }

    @Test fun aRefusedBlockComesBackWithTheSameTime() {
        sink.configure(sinkConfig(pcm(delay = 480)))
        received.isFull = true
        assertFalse(sink.handleBuffer(block, 1_000_000, 1))
        received.isFull = false
        assertTrue(sink.handleBuffer(block, 1_000_000, 1))

        assertEquals(listOf(990_000L, 990_000L), received.timesUs)
    }

    @Test fun theNextFormatBringsItsOwnLead() {
        sink.configure(sinkConfig(pcm(delay = 1_024)))
        sink.configure(sinkConfig(pcm(delay = 0)))
        assertTrue(sink.handleBuffer(block, 5_000_000, 1))

        assertEquals(listOf(5_000_000L), received.timesUs)
    }

    @Test fun compressedOutputPassesThroughUntouched() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).setSampleRate(48_000).setChannelCount(2).setEncoderDelay(1_024).build()
        sink.configure(sinkConfig(format))
        assertTrue(sink.handleBuffer(block, 40_000, 1))

        assertEquals(format, received.format)
        assertEquals(listOf(40_000L), received.timesUs)
    }
}
