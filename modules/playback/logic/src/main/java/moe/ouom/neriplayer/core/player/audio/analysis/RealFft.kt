package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 定长实数 FFT，只输出功率谱。
 *
 * 把 N 点实数序列折叠成 N/2 点复数序列，用基 4 蝶形计算，再还原出实数谱；
 * 工作区在构造时一次分配，逐帧调用不产生垃圾。
 */
internal class RealFft(val size: Int) {
    private val half = size / 2
    private val re = FloatArray(half)
    private val im = FloatArray(half)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2.0 * PI * it / size)).toFloat() }
    private val unfoldCos = FloatArray(half) { cos(2.0 * PI * it / size).toFloat() }
    private val unfoldSin = FloatArray(half) { sin(2.0 * PI * it / size).toFloat() }
    private val reversed = bitReversal(size)
    private val leadingPairs = half.countTrailingZeroBits() % 2 == 1
    private val stages = quarterStages(half, if (leadingPairs) 2 else 1)

    /** 加汉宁窗后写出 `size / 2 + 1` 个功率值，已按窗能量归一。 */
    fun powerSpectrum(input: FloatArray, offset: Int, output: FloatArray) {
        for (index in 0 until half) {
            val target = reversed[index]
            val source = offset + 2 * index
            re[target] = input[source] * window[2 * index]
            im[target] = input[source + 1] * window[2 * index + 1]
        }
        if (leadingPairs) combinePairs()
        for (stage in stages) stage.run(re, im)
        unfold(output)
    }

    /** 点数不是 4 的幂时，先用一级基 2 补齐。 */
    private fun combinePairs() {
        for (pair in 0 until half / 2) {
            val index = 2 * pair
            val oddRe = re[index + 1]
            val oddIm = im[index + 1]
            re[index + 1] = re[index] - oddRe
            im[index + 1] = im[index] - oddIm
            re[index] += oddRe
            im[index] += oddIm
        }
    }

    /** 从折叠后的复数谱还原实数谱；第 k 与 N/2 - k 个频点共用同一组中间量。 */
    private fun unfold(output: FloatArray) {
        val scale = 1f / (size.toFloat() * size * HANN_POWER)
        val dc = re[0] + im[0]
        val nyquist = re[0] - im[0]
        output[0] = dc * dc * scale
        output[half] = nyquist * nyquist * scale
        for (k in 1..half / 2) {
            val mirror = half - k
            val evenRe = re[k] + re[mirror]
            val evenIm = im[k] - im[mirror]
            val oddRe = im[k] + im[mirror]
            val oddIm = re[mirror] - re[k]
            val turnedRe = oddRe * unfoldCos[k] + oddIm * unfoldSin[k]
            val turnedIm = oddIm * unfoldCos[k] - oddRe * unfoldSin[k]
            output[k] = (square(evenRe + turnedRe) + square(evenIm + turnedIm)) * 0.5f * scale
            output[mirror] = (square(evenRe - turnedRe) + square(evenIm - turnedIm)) * 0.5f * scale
        }
    }

    private fun square(value: Float): Float = value * value

    private companion object {
        const val HANN_POWER = 0.375f

        fun bitReversal(size: Int): IntArray {
            require(size >= 8 && size.countOneBits() == 1) { "FFT 长度必须是不小于 8 的 2 的幂" }
            val shift = 33 - size.countTrailingZeroBits()
            return IntArray(size / 2) { Integer.reverse(it) ushr shift }
        }

        fun quarterStages(points: Int, firstSpan: Int): List<QuarterStage> =
            generateSequence(firstSpan) { it * 4 }.takeWhile { it < points }.map(::QuarterStage).toList()
    }
}

/**
 * 一级基 4 蝶形，把四段长 [span] 的子序列合成一段。
 *
 * 旋转因子按使用顺序连续存放，比在一张大表里跳着取更合缓存。
 */
private class QuarterStage(private val span: Int) {
    private val turns = FloatArray(span * 6).also { table ->
        for (index in 0 until span) {
            for (multiple in 1..3) {
                val angle = 2.0 * PI * index * multiple / (span * 4)
                table[index * 6 + multiple * 2 - 2] = cos(angle).toFloat()
                table[index * 6 + multiple * 2 - 1] = sin(angle).toFloat()
            }
        }
    }

    fun run(re: FloatArray, im: FloatArray) {
        for (group in re.indices step span * 4) combine(re, im, group)
    }

    private fun combine(re: FloatArray, im: FloatArray, group: Int) {
        val turns = turns
        var turn = 0
        for (a in group until group + span) {
            // 输入按位倒序排列，因此第二段对应两倍角，第三段对应一倍角
            val b = a + span
            val c = b + span
            val d = c + span
            val cRe = re[c] * turns[turn] + im[c] * turns[turn + 1]
            val cIm = im[c] * turns[turn] - re[c] * turns[turn + 1]
            val bRe = re[b] * turns[turn + 2] + im[b] * turns[turn + 3]
            val bIm = im[b] * turns[turn + 2] - re[b] * turns[turn + 3]
            val dRe = re[d] * turns[turn + 4] + im[d] * turns[turn + 5]
            val dIm = im[d] * turns[turn + 4] - re[d] * turns[turn + 5]
            turn += 6
            val evenRe = re[a] + bRe
            val evenIm = im[a] + bIm
            val evenDiffRe = re[a] - bRe
            val evenDiffIm = im[a] - bIm
            val oddRe = cRe + dRe
            val oddIm = cIm + dIm
            val oddDiffRe = cRe - dRe
            val oddDiffIm = cIm - dIm
            re[a] = evenRe + oddRe
            im[a] = evenIm + oddIm
            re[c] = evenRe - oddRe
            im[c] = evenIm - oddIm
            re[b] = evenDiffRe + oddDiffIm
            im[b] = evenDiffIm - oddDiffRe
            re[d] = evenDiffRe - oddDiffIm
            im[d] = evenDiffIm + oddDiffRe
        }
    }
}
