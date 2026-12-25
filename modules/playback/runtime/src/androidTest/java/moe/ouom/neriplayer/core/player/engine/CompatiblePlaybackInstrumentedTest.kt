package moe.ouom.neriplayer.core.player.engine

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.output.OffloadTrackSelector
import moe.ouom.neriplayer.core.player.audio.output.SystemAudioOffload
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 正在放的歌要在兼容播放模式打开和关闭时马上换解码器，而且接着原来的位置放 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class CompatiblePlaybackInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val decoders = LinkedBlockingQueue<String>()
    private lateinit var player: ExoPlayer
    private lateinit var selector: OffloadTrackSelector

    @After
    fun tearDown() {
        setCompatible(false)
        if (::player.isInitialized) onMain { player.release() }
    }

    @Test
    fun aacSwitchesDecodersWhilePlaying() = assertSwitches("compatible-playback.m4a")

    @Test
    fun mp3SwitchesDecodersWhilePlaying() = assertSwitches("compatible-playback.mp3")

    @Test
    fun opusSwitchesDecodersWhilePlaying() = assertSwitches("compatible-playback.ogg")

    private fun assertSwitches(asset: String) {
        onMain { start(asset) }
        assertFalse("一开始应该用系统解码器", nextDecoder().isFfmpeg())
        val before = awaitPositionPast(3_000L)

        setCompatible(true)
        onMain { selector.onDecoderChoiceChanged() }
        assertTrue("打开后应该换成内置 FFmpeg", nextDecoder().isFfmpeg())
        val during = assertContinuesFrom(before)

        setCompatible(false)
        onMain { selector.onDecoderChoiceChanged() }
        assertFalse("关闭后应该换回系统解码器", nextDecoder().isFfmpeg())
        assertContinuesFrom(during)
    }

    /** 换好解码器时就该在原来的位置附近，从头放起的话这里会小得多 */
    private fun assertContinuesFrom(before: Long): Long {
        val resumed = position()
        assertTrue("从 $before ms 跳到了 $resumed ms", resumed in before - 100L..before + 3_000L)
        return awaitPositionPast(resumed + 500L)
    }

    private fun start(asset: String) {
        val context = instrumentation.targetContext
        selector = OffloadTrackSelector(context, SystemAudioOffload(requiresPcm = { true })) {}
        val renderers = ReactiveRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        player = ExoPlayer.Builder(context, renderers).setTrackSelector(selector).build().apply {
            volume = 0f
            addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long
                ) {
                    decoders += decoderName
                }

                override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
                    decoders += "error ${error.errorCodeName}: ${error.cause}"
                }
            })
            setMediaItem(MediaItem.fromUri("asset:///$asset"))
            prepare()
            play()
        }
    }

    private fun setCompatible(enabled: Boolean) {
        PlayerManager.playerPreferences.updateOutput { it.copy(compatiblePlaybackEnabled = enabled) }
    }

    private fun nextDecoder(): String {
        val name = decoders.poll(10, TimeUnit.SECONDS)
        assertNotNull("10 秒内没有新的解码器", name)
        assertFalse(name, requireNotNull(name).startsWith("error"))
        return name
    }

    private fun String.isFfmpeg() = startsWith("ffmpeg", ignoreCase = true)

    private fun awaitPositionPast(targetMs: Long): Long {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            position().let { if (it >= targetMs) return it }
            Thread.sleep(50)
        }
        throw AssertionError("播放停在 ${position()} ms，没有到 $targetMs ms")
    }

    private fun position(): Long {
        var position = 0L
        onMain { position = player.currentPosition }
        return position
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
}
