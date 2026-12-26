package moe.ouom.neriplayer.core.player.engine

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin
import moe.ouom.neriplayer.core.player.audio.processing.StereoBalanceAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class SpeedPitchAudioProcessorChainTest {
    private val balance = StereoBalanceAudioProcessor { 0f }
    private val chain = SpeedPitchAudioProcessorChain(balance)
    private val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))

    @Test
    fun `a stretch at the reported speed and pitch comes to an end`() {
        // 用户日志里停住时正是 1.85 倍速、0.9 音调，这几个长度用 Media3 自带的链都收不完
        listOf(5_009, 6_275, 12_605).forEach { frames ->
            start(speed = 1.85f, pitch = 0.9f)
            assertEquals(playedBySonicAlone(1.85f, 0.9f, frames), play(frames))
        }
    }

    @Test
    fun `a single frame at a low pitch comes to an end`() {
        start(speed = 1f, pitch = 0.3f)

        assertEquals(playedBySonicAlone(1f, 0.3f, 1), play(1))
    }

    @Test
    fun `dragging speed and pitch never leaves a stretch unfinished`() {
        val speeds = listOf(0.25f, 0.7f, 1f, 1.4f, 1.85f, 2.65f)
        val pitches = listOf(0.25f, 0.4f, 0.55f, 0.75f, 0.9f, 1.2f)
        var frames = 1_500
        for (speed in speeds) for (pitch in pitches) {
            start(speed, pitch)
            assertEquals("$speed 倍速、$pitch 音调", playedBySonicAlone(speed, pitch, frames), play(frames))
            frames += 211
        }
    }

    @Test
    fun `media time follows the speed and processors keep their order`() {
        start(speed = 2f, pitch = 0.9f)
        play(44_100)

        assertSame(balance, chain.audioProcessors.first())
        assertEquals(3, chain.audioProcessors.size)
        assertSame(chain.audioProcessors, chain.audioProcessors)
        assertTrue(abs(chain.getMediaDuration(1_000_000L) - 2_000_000L) < 1_000L)
    }

    private fun start(speed: Float, pitch: Float) {
        chain.applyPlaybackParameters(PlaybackParameters(speed, pitch))
        pipeline.configure(FORMAT)
        pipeline.flush(StreamMetadata.DEFAULT)
    }

    /** 送入一段声音再收尾，返回实际放出的帧数 */
    private fun play(frames: Int): Int {
        val input = tone(frames)
        var played = 0
        while (input.hasRemaining()) {
            pipeline.queueInput(input)
            var output = takeOutput()
            while (output > 0) {
                played += output
                output = takeOutput()
            }
        }
        pipeline.queueEndOfStream()
        var rounds = 0
        while (!pipeline.isEnded) {
            assertTrue("收尾一直没有结束", rounds++ < MAX_DRAIN_ROUNDS)
            played += takeOutput()
        }
        return played
    }

    private fun takeOutput(): Int {
        val output = pipeline.output
        val frames = output.remaining() / FORMAT.bytesPerFrame
        output.position(output.limit())
        return frames
    }

    /** 前面没有别的处理器时只会收到一次结束通知，放出的长度就是标准答案 */
    private fun playedBySonicAlone(speed: Float, pitch: Float, frames: Int): Int {
        val sonic = SonicAudioProcessor().apply {
            setSpeed(speed)
            setPitch(pitch)
            configure(FORMAT)
            flush(StreamMetadata.DEFAULT)
        }
        if (!sonic.isActive) return frames
        sonic.queueInput(tone(frames))
        val whilePlaying = sonic.output.remaining()
        sonic.queueEndOfStream()
        return (whilePlaying + sonic.output.remaining()) / FORMAT.bytesPerFrame
    }

    private fun tone(frames: Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * FORMAT.bytesPerFrame).order(ByteOrder.nativeOrder())
        repeat(frames) { index ->
            val sample = (8_000 * sin(index * 0.05)).toInt().toShort()
            buffer.putShort(sample).putShort(sample)
        }
        buffer.flip()
        return buffer
    }

    private companion object {
        val FORMAT = AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        const val MAX_DRAIN_ROUNDS = 200
    }
}
