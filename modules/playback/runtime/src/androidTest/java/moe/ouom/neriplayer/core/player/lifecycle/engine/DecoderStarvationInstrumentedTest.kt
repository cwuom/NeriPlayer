package moe.ouom.neriplayer.core.player.lifecycle.engine

import android.content.Context
import android.media.MediaCodec
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import moe.ouom.neriplayer.core.player.audio.output.OffloadTrackSelector
import moe.ouom.neriplayer.core.player.audio.output.SystemAudioOffload
import moe.ouom.neriplayer.core.player.audio.output.reselectDecoder
import moe.ouom.neriplayer.core.player.engine.ReactiveRenderersFactory
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 系统解码器跟不上播放时声音会一直断，换成内置 FFmpeg 后要能连续放下去 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class DecoderStarvationInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val scope = CoroutineScope(SupervisorJob())
    private val engine = PlayerEngineHandles(mediaCacheMigrationScope = { scope })
    private val underruns = CopyOnWriteArrayList<Long>()
    private val decoders = CopyOnWriteArrayList<String>()
    private val switchPositionMs = AtomicLong(-1L)

    @Volatile
    private var bundledDecoder = false

    @After
    fun tearDown() {
        if (engine.isPlayerInitialized()) onMain { engine.player.release() }
        scope.cancel()
    }

    @Test
    fun starvedPlaybackRecoversWithTheBundledDecoder() {
        onMain { start(fallback = true) }

        val switchedAt = awaitTrue("没有换成内置 FFmpeg") { decoders.any { it.startsWith("ffmpeg") } }
        assertTrue(engine.decoderStarvationFallbackActive)
        val before = switchPositionMs.get()
        val after = position()
        assertTrue("换解码器时从 $before ms 跳到了 $after ms", after in before - 100L..before + 1_000L)

        // 换解码器本身会断一下，之后就该一直连续
        Thread.sleep(SETTLE_MS)
        val from = position()
        Thread.sleep(STEADY_MS)
        val played = position() - from
        assertTrue("$STEADY_MS ms 里只放了 $played ms", played in STEADY_MS - 300L..STEADY_MS + 300L)
        assertEquals("换完以后还在断", 0, underruns.count { it > switchedAt + SETTLE_MS })
    }

    /** 没有这个切换时确实会一直断，证明上一个测试测的是切换的效果 */
    @Test
    fun starvedPlaybackKeepsBreakingWithoutTheSwitch() {
        onMain { start(fallback = false) }

        awaitTrue("放慢解码后没有断音") { underruns.size >= 5 }

        assertFalse(decoders.any { it.startsWith("ffmpeg") })
        assertFalse(engine.decoderStarvationFallbackActive)
    }

    /** 解码正常时，拖动、暂停、变速和换歌都不该触发切换 */
    @Test
    fun ordinaryPlayerActionsKeepThePlatformDecoder() {
        onMain { start(fallback = true, slow = false) }
        awaitTrue("没有开始播放") { position() > 500L }

        repeat(10) { step -> act { it.seekTo(step * 1_700L % 9_000L) } }
        repeat(5) {
            act { it.pause() }
            act { it.play() }
        }
        repeat(4) { step -> act { it.setPlaybackSpeed(if (step % 2 == 0) 1.5f else 0.8f) } }
        repeat(4) {
            act {
                it.setMediaItem(MediaItem.fromUri(SONG))
                it.prepare()
            }
        }

        assertFalse("断音 ${underruns.size} 次，解码器 $decoders", engine.decoderStarvationFallbackActive)
        assertFalse(decoders.any { it.startsWith("ffmpeg") })
    }

    /** 剪掉开头的 M4A 换解码器时，Media3 会跳回上一次拖动到的位置 */
    @Test
    fun trimmedSongKeepsItsPositionWhenTheDecoderChanges() {
        onMain { start(fallback = false, slow = false, song = trimmedSong()) }
        awaitTrue("没有开始播放") { position() > 2_000L }
        changeDecoder(bundled = true, name = "播放中")

        act { it.pause() }
        changeDecoder(bundled = false, name = "暂停时")
        val paused = position()
        Thread.sleep(300)
        assertEquals("暂停时位置动了", paused, position())

        act { it.seekTo(5_000L) }
        onMain { engine.player.play() }
        awaitTrue("拖动后没有接着放") { position() > 6_000L }
        changeDecoder(bundled = true, name = "拖动以后")
        val from = position()
        awaitTrue("换完以后没有接着放") { position() > from + 500L }
    }

    private fun changeDecoder(bundled: Boolean, name: String) {
        var before = 0L
        onMain {
            before = engine.player.currentPosition
            bundledDecoder = bundled
            engine.player.reselectDecoder()
        }
        awaitTrue("$name 没有换解码器") { decoders.last().startsWith("ffmpeg") == bundled }
        repeat(10) {
            val now = position()
            assertTrue("$name 从 $before ms 跳到了 $now ms", now in before - 100L..before + 2_500L)
            Thread.sleep(100)
        }
    }

    /**
     * 播放正常时，时间和位置的差应该一直不变。播放线程睡着时读到的位置会落后，
     * 主线程忙的时候结果又会晚到，两样都不能让进度显得更慢
     */
    @Test
    fun aBusyMainThreadDoesNotMakePlaybackLookSlow() {
        onMain { start(fallback = false, slow = false) }
        awaitTrue("没有开始播放") { position() > 1_500L }

        val prompt = lags(busyMs = 0L)
        val delayed = lags(busyMs = 300L)

        val spread = prompt.max() - prompt.min()
        assertTrue("主线程空闲时差 $spread ms", spread < 150L)
        val slower = delayed.max() - prompt.max()
        assertTrue("主线程忙时进度显得慢了 $slower ms", slower < 100L)
    }

    private fun lags(busyMs: Long): List<Long> {
        val lags = CopyOnWriteArrayList<Long>()
        repeat(LAG_SAMPLES) {
            onMain {
                engine.player.requestPlaybackMoment { lags += checkNotNull(it).run { realtimeMs - positionMs } }
                Thread.sleep(busyMs)
            }
            Thread.sleep(170)
        }
        awaitTrue("没有都取到") { lags.size == LAG_SAMPLES }
        return lags
    }

    /** 把剪辑起点改到第 11 帧中间 */
    private fun trimmedSong(): Uri {
        val context = instrumentation.targetContext
        val bytes = context.assets.open("compatible-playback.m4a").use { it.readBytes() }
        val editList = String(bytes, Charsets.ISO_8859_1).indexOf("elst")
        ByteBuffer.wrap(bytes).putInt(editList + 16, 10 * 1_024 + 500)
        return File(context.cacheDir, "trimmed.m4a").apply { writeBytes(bytes) }.toUri()
    }

    private fun act(action: (ExoPlayer) -> Unit) {
        onMain { action(engine.player) }
        Thread.sleep(250)
    }

    private fun start(fallback: Boolean, slow: Boolean = true, song: Uri = SONG.toUri()) {
        val context = instrumentation.targetContext
        val selector = OffloadTrackSelector(context, SystemAudioOffload(requiresPcm = { true })) {}
        val renderers = (if (slow) SlowPlatformDecoderRenderers(context) else ReactiveRenderersFactory(context))
            .setDecoderStarvation { bundledDecoder || engine.decoderStarvationFallbackActive }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val player = ExoPlayer.Builder(context, renderers)
            .setTrackSelector(selector)
            .experimentalSetDynamicSchedulingEnabled(true)
            .build()
        engine.attachPlayer(player)
        player.volume = 0f
        player.addAnalyticsListener(recorder())
        if (fallback) {
            player.addAnalyticsListener(
                DecoderStarvationFallback(
                    engine = engine,
                    sampleThreadLoad = {},
                    applyDecoderChoice = {
                        switchPositionMs.set(player.currentPosition)
                        player.reselectDecoder()
                    },
                    requestMoment = { onResult -> player.requestPlaybackMoment(onResult) }
                )
            )
        }
        player.setMediaItem(MediaItem.fromUri(song))
        player.prepare()
        player.play()
    }

    private fun recorder() = object : AnalyticsListener {
        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            decoders += decoderName
        }

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long
        ) {
            underruns += SystemClock.elapsedRealtime()
        }
    }

    private fun awaitTrue(message: String, condition: () -> Boolean): Long {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return SystemClock.elapsedRealtime()
            Thread.sleep(20)
        }
        throw AssertionError("$message：解码器 $decoders，断音 ${underruns.size} 次，放到 ${position()} ms")
    }

    private fun position(): Long {
        var position = 0L
        onMain { position = engine.player.currentPosition }
        return position
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private companion object {
        const val SONG = "asset:///compatible-playback.m4a"
        const val SETTLE_MS = 1_500L
        const val STEADY_MS = 4_000L
        const val LAG_SAMPLES = 10
    }
}

/** 照荣耀 X20 日志里的速度出声音：23 毫秒的一帧要等 34 毫秒 */
@OptIn(UnstableApi::class)
private class SlowPlatformDecoderRenderers(context: Context) : ReactiveRenderersFactory(context) {
    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
        val real = super.getCodecAdapterFactory()
        return MediaCodecAdapter.Factory { SlowCodec(real.createAdapter(it)) }
    }
}

@OptIn(UnstableApi::class)
private class SlowCodec(private val real: MediaCodecAdapter) : MediaCodecAdapter by real {
    private var nextFrameAtMs = 0L

    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        val now = SystemClock.elapsedRealtime()
        if (now < nextFrameAtMs) return MediaCodec.INFO_TRY_AGAIN_LATER
        val index = real.dequeueOutputBufferIndex(bufferInfo)
        if (index >= 0) nextFrameAtMs = maxOf(nextFrameAtMs + SLOW_FRAME_MS, now)
        return index
    }

    private companion object {
        const val SLOW_FRAME_MS = 34L
    }
}
