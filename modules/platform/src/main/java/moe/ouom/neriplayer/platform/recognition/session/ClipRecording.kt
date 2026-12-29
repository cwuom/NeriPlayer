package moe.ouom.neriplayer.platform.recognition.session

import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip

/** 数字静音：麦克风被系统关掉、或者没有应用在放声音时，读到的几乎全是零 */
private const val SILENT_PEAK = 1e-4f

/**
 * 从听到声音开始攒录音。录音线程写，识别流程读。
 *
 * 开头的静音不算在内：识别系统声音时，用户同意之后还要切过去放歌。
 */
internal class ClipRecording(private val sampleRate: Int, maxSeconds: Int) {
    private val samples = FloatArray(sampleRate * maxSeconds)

    /** 只有录音线程会碰它 */
    private val levels = FloatArray(SOUNDPRINT_BARS)

    /** 先写数组再更新它，读到这个数的线程一定看得到前面的采样 */
    private val written = MutableStateFlow(0)

    /** 返回还要不要继续录 */
    fun append(block: FloatArray, count: Int): Boolean {
        val size = written.value
        if (size == 0 && (0 until count).all { abs(block[it]) < SILENT_PEAK }) return true
        val taken = minOf(count, samples.size - size)
        block.copyInto(samples, size, 0, taken)
        written.value = size + taken
        return size + taken < samples.size
    }

    /** 录到现在的样子；只在录音线程里、[append] 之后调用 */
    fun soundprint(block: FloatArray, count: Int): Soundprint {
        val size = written.value
        if (size == 0) return Soundprint.Empty
        val filled = (0 until SOUNDPRINT_BARS).count { samples.size.barStart(it + 1) <= size }
        for (bar in 0 until filled) {
            // 录过的一格不会再变，算过一次就留着
            if (levels[bar] == 0f) levels[bar] = loudness(samples, samples.size.barStart(bar), samples.size.barStart(bar + 1))
        }
        return Soundprint(levels.copyOf(filled), loudness(block, 0, count))
    }

    suspend fun awaitSound() {
        written.first { it > 0 }
    }

    suspend fun awaitSeconds(seconds: Int) {
        written.first { it >= minOf(seconds * sampleRate, samples.size) }
    }

    fun clip(): RecognitionClip = RecognitionClip(samples.copyOf(written.value), sampleRate)
}
