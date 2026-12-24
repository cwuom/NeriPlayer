package moe.ouom.neriplayer.ui.playback.visual.mod

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Half
import androidx.annotation.RequiresApi
import java.nio.ShortBuffer
import moe.ouom.neriplayer.mod.ui.ShaderUniforms

/**
 * 着色器里的 `uniform shader spectrum;` 和 `uniform shader waveform;`
 *
 * 各是一条一个点高的图：着色器按位置取一个点就是那一段频率有多响，不用为了画频谱去唤醒脚本。
 * 两个都没声明时什么也不创建，也没有人去听
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class ModLiveTextures private constructor(private val spectrum: Strip?, private val waveform: Strip?) {
    private val strips = ModLiveStrips(drawsWaveform = waveform != null)

    /** 一直运行到被取消 */
    suspend fun listen() = strips.listen()

    fun advance(now: Long) {
        strips.advance(now)
        upload()
    }

    /** 画一张不动的图时，用编出来的声音 */
    fun freeze(seconds: Float, level: Float, beat: Float) {
        strips.freeze(seconds, level, beat)
        upload()
    }

    private fun upload() {
        spectrum?.show({ strips.bands[it] }, { strips.peaks[it] })
        waveform?.show({ strips.wave[it] * 0.5f + 0.5f }, { 0f })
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
        private const val CHANNELS = 4
        private val OPAQUE = half(1f)

        /** 直接把 [Half.toHalf] 的结果写进数组，lint 会当成转换成了别的类型 */
        private fun half(value: Float): Short = Half.toHalf(value)

        fun of(shader: RuntimeShader, declared: ShaderUniforms): ModLiveTextures? {
            val spectrum = if (ModLiveStrips.SPECTRUM in declared.inputs) Strip(shader, ModLiveStrips.SPECTRUM, ModLiveStrips.BANDS) else null
            val waveform = if (ModLiveStrips.WAVEFORM in declared.inputs) Strip(shader, ModLiveStrips.WAVEFORM, ModLiveStrips.POINTS) else null
            if (spectrum == null && waveform == null) return null
            // 没有放进图之前着色器读到的是空的，先放一张全是零的
            return ModLiveTextures(spectrum, waveform).apply { upload() }
        }
    }
}
