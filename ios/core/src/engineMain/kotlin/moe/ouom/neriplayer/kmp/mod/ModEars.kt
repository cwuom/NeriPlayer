package moe.ouom.neriplayer.kmp.mod

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.AppModLive
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.live.ModLive
import moe.ouom.neriplayer.ui.playback.visual.mod.ModLiveStrips

/**
 * 正在播放的声音从这里交给模组和画面。没有人听的时候 Swift 那边不会留下任何声音
 *
 * 除了 [observeWanted]，都只在同一条线程上调用
 */
class ModEars internal constructor(
    screen: HostScreen, private val player: PlayerController, private val work: CoroutineScope, private val ui: CoroutineScope
) {
    private val tap = LiveSound.tap
    private val wanted = MutableStateFlow(false)
    private var rate = 0
    private var expectedUs = 0L

    @Volatile
    private var positionMs = 0L

    @Volatile
    private var speed = 1f

    // 投放到别的设备由系统接管，声音仍然先经过这里
    internal val live: ModLive = AppModLive(screen.isShown, casting = { false }, LiveSound.state, { positionMs }, { speed })

    init {
        tap.setDemandListener { wanted.value = it }
        prepare(PLAIN_RATE)
    }

    internal fun start() {
        ui.launch { player.state.map { it.status == PlaybackStatus.PLAYING }.distinctUntilChanged().collect(tap::setPlaying) }
    }

    private fun prepare(sampleRate: Int) {
        rate = sampleRate
        tap.configure(sampleRate, 1, C.ENCODING_PCM_FLOAT)
    }

    /** 开始有人听和不再有人听时通知，在主线程上 */
    fun observeWanted(onChange: (Boolean) -> Unit): Subscription = Subscription(ui.launch { wanted.collect { onChange(it) } })

    /** 换了一首歌，之前留下的作废 */
    fun restart() {
        tap.restart()
        expectedUs = UNKNOWN
    }

    /** [timeUs] 是歌里的时刻。[samples] 里是单声道的小数，低位在前 */
    internal fun write(samples: ByteArray, bytes: Int, sampleRate: Int, timeUs: Long) {
        if (rate != sampleRate) prepare(sampleRate)
        // 拖动过进度，前后接不上
        if (abs(timeUs - expectedUs) > GAP_US) tap.restart()
        expectedUs = timeUs + bytes / Float.SIZE_BYTES * 1_000_000L / sampleRate
        tap.write(ByteBuffer.wrap(samples, 0, bytes).order(ByteOrder.LITTLE_ENDIAN), timeUs)
    }

    /** 正听到的是歌里的哪一刻 */
    fun moved(positionUs: Long, speed: Float) {
        positionMs = positionUs / 1_000
        this.speed = speed
        tap.onPosition(positionUs, speed)
    }

    /** 着色器要画频谱或波形时，每一层画面各要一份 */
    fun strips(shader: MetalShader): ModStrips? = if (shader.usesSpectrum || shader.usesWaveform) ModStrips(ModLiveStrips(shader.usesWaveform), work) else null

    private companion object {
        const val PLAIN_RATE = 48_000
        const val GAP_US = 50_000L
        const val UNKNOWN = Long.MIN_VALUE / 2
    }
}

/** 给着色器用的频谱和波形。只在画面动着的时候听 */
class ModStrips internal constructor(internal val strips: ModLiveStrips, private val work: CoroutineScope) {
    private var listening: Job? = null

    fun setListening(isListening: Boolean) {
        if (isListening == (listening != null)) return
        listening?.cancel()
        listening = if (isListening) work.launch { strips.listen() } else null
    }

    /** 画一张不动的图时，用编出来的声音 */
    fun freeze(seconds: Float, level: Float) = strips.freeze(seconds, level, beat = 0f)

    /** 画每一帧之前调用一次 */
    fun advance(nanos: Long) = strips.advance(nanos)

    companion object {
        const val BANDS = ModLiveStrips.BANDS
        const val POINTS = ModLiveStrips.POINTS
    }
}
