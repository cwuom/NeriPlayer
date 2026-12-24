package moe.ouom.neriplayer.ui.playback.visual.mod

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Half
import androidx.annotation.RequiresApi
import java.nio.ShortBuffer
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.audio.live.SoundRequest
import moe.ouom.neriplayer.mod.live.LiveSamples
import moe.ouom.neriplayer.mod.ui.ShaderUniforms

/**
 * 着色器里的 `uniform shader spectrum;` 和 `uniform shader waveform;`
 *
 * 各是一条一个点高的图：着色器按位置取一个点就是那一段频率有多响，不用为了画频谱去唤醒脚本。
 * 两个都没声明时什么也不创建，也没有人去听
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class ModLiveTextures private constructor(private val spectrum: Strip?, private val waveform: Strip?) {
    private class Latest(val bands: FloatArray, val waveform: FloatArray)

    @Volatile
    private var latest: Latest? = null
    private val bands = FloatArray(BANDS)
    private val peaks = FloatArray(BANDS)
    private val target = FloatArray(BANDS)
    private val wave = FloatArray(POINTS)
    private val targetWave = FloatArray(POINTS)
    private var updatedNanos = 0L

    /** 一直运行到被取消 */
    suspend fun listen() = LiveSound.listen(SoundRequest(BANDS, FRAMES_PER_SECOND, if (waveform == null) 0 else POINTS)) {
        latest = Latest(it.bands.copyOf(), it.waveform.copyOf())
    }

    /** 画面比分析快，中间的几帧往新的值靠过去；没有新的声音就慢慢落到零 */
    fun advance(now: Long) {
        val heard = latest
        latest = null
        if (heard != null) updatedNanos = now
        val silent = now - updatedNanos > SILENT_NANOS
        if (heard != null) {
            heard.bands.copyInto(target)
            heard.waveform.copyInto(targetWave)
        } else if (silent) {
            target.fill(0f)
            targetWave.fill(0f)
        }
        for (band in 0 until BANDS) {
            bands[band] += (target[band] - bands[band]) * if (silent) FADE else FOLLOW
            peaks[band] = maxOf(bands[band], peaks[band] - PEAK_FALL)
        }
        for (point in 0 until POINTS) wave[point] += (targetWave[point] - wave[point]) * FOLLOW
        upload()
    }

    /** 画一张不动的图时，用编出来的声音 */
    fun freeze(seconds: Float, level: Float, beat: Float) {
        for (band in 0 until BANDS) {
            bands[band] = LiveSamples.band((band + 0.5f) / BANDS, seconds, level, beat)
            peaks[band] = (bands[band] + 0.04f).coerceAtMost(1f)
        }
        for (point in 0 until POINTS) wave[point] = LiveSamples.wave(point.toFloat() / POINTS, seconds, level)
        upload()
    }

    private fun upload() {
        spectrum?.show({ bands[it] }, { peaks[it] })
        waveform?.show({ wave[it] * 0.5f + 0.5f }, { 0f })
    }

    private class Strip(private val shader: RuntimeShader, private val name: String, private val width: Int) {
        /** 上一张可能还在画，所以两张轮流用 */
        private val bitmaps = List(2) { Bitmap.createBitmap(width, 1, Bitmap.Config.RGBA_F16) }
        private val pixels = ShortArray(width * CHANNELS)
        private val buffer = ShortBuffer.wrap(pixels)
        private var turn = 0

        /** 每一帧都要做，内联以后不用新建任何回调 */
        inline fun show(red: (index: Int) -> Float, green: (index: Int) -> Float) {
            repeat(width) { index ->
                val at = index * CHANNELS
                pixels[at] = half(red(index))
                pixels[at + 1] = half(green(index))
                pixels[at + 3] = OPAQUE
            }
            buffer.rewind()
            turn = 1 - turn
            val bitmap = bitmaps[turn].apply { copyPixelsFromBuffer(buffer) }
            // 里面是数值而不是颜色，不能跟着屏幕的色域换算
            shader.setInputBuffer(name, BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            })
        }
    }

    companion object {
        const val SPECTRUM = "spectrum"
        const val WAVEFORM = "waveform"
        private const val BANDS = 64
        private const val POINTS = 128
        private const val CHANNELS = 4
        private const val FRAMES_PER_SECOND = 30
        private const val FOLLOW = 0.55f
        private const val FADE = 0.12f
        private const val PEAK_FALL = 0.006f
        private const val SILENT_NANOS = 250_000_000L
        private val OPAQUE = half(1f)

        /** 直接把 [Half.toHalf] 的结果写进数组，lint 会当成转换成了别的类型 */
        private fun half(value: Float): Short = Half.toHalf(value)

        fun of(shader: RuntimeShader, declared: ShaderUniforms): ModLiveTextures? {
            val spectrum = if (SPECTRUM in declared.inputs) Strip(shader, SPECTRUM, BANDS) else null
            val waveform = if (WAVEFORM in declared.inputs) Strip(shader, WAVEFORM, POINTS) else null
            if (spectrum == null && waveform == null) return null
            // 没有放进图之前着色器读到的是空的，先放一张全是零的
            return ModLiveTextures(spectrum, waveform).apply { upload() }
        }
    }
}
