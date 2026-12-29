package moe.ouom.neriplayer.platform.recognition.fingerprint

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 长度为 2 的幂的单精度正变换，运算次序与 KISS FFT 一致。
 *
 * 曲库里的指纹由那套实现算出，舍入误差会改变相邻频点谁更高，所以次序不能随意调整。
 * 缓冲区反复使用，同一个实例不能并发调用。
 */
internal class RealFft(private val size: Int) {
    private val cosTable = FloatArray(size) { cos(-2 * PI / size * it).toFloat() }
    private val sinTable = FloatArray(size) { sin(-2 * PI / size * it).toFloat() }
    private val radices = radicesOf(size)
    private val real = FloatArray(size)
    private val imaginary = FloatArray(size)

    /** 把 [input] 的功率谱写进 [power]，后者的长度决定取多少个频点 */
    fun powerSpectrum(input: FloatArray, power: FloatArray) {
        transform(input, Block(start = 0, length = size), from = 0, stride = 1, level = 0)
        for (bin in power.indices) {
            power[bin] = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
        }
    }

    private class Block(val start: Int, val length: Int)

    private fun transform(input: FloatArray, block: Block, from: Int, stride: Int, level: Int) {
        val radix = radices[level]
        val part = block.length / radix
        for (index in 0 until radix) {
            val start = block.start + index * part
            if (part == 1) {
                real[start] = input[from + index * stride]
                imaginary[start] = 0f
            } else {
                transform(input, Block(start, part), from + index * stride, stride * radix, level + 1)
            }
        }
        if (radix == 4) combineFour(block.start, part, stride) else combineTwo(block.start, part, stride)
    }

    private fun combineTwo(start: Int, part: Int, stride: Int) {
        for (index in start until start + part) {
            val turned = index + part
            val twiddle = (index - start) * stride
            val re = turnedReal(turned, twiddle)
            val im = turnedImaginary(turned, twiddle)
            real[turned] = real[index] - re
            imaginary[turned] = imaginary[index] - im
            real[index] += re
            imaginary[index] += im
        }
    }

    private fun combineFour(start: Int, part: Int, stride: Int) {
        for (offset in 0 until part) {
            val first = start + offset
            val second = first + part
            val third = second + part
            val fourth = third + part
            val twiddle = offset * stride
            val re1 = turnedReal(second, twiddle)
            val im1 = turnedImaginary(second, twiddle)
            val re2 = turnedReal(third, twiddle * 2)
            val im2 = turnedImaginary(third, twiddle * 2)
            val re3 = turnedReal(fourth, twiddle * 3)
            val im3 = turnedImaginary(fourth, twiddle * 3)
            val evenRe = real[first] - re2
            val evenIm = imaginary[first] - im2
            real[first] += re2
            imaginary[first] += im2
            val sumRe = re1 + re3
            val sumIm = im1 + im3
            val differenceRe = re1 - re3
            val differenceIm = im1 - im3
            real[third] = real[first] - sumRe
            imaginary[third] = imaginary[first] - sumIm
            real[first] += sumRe
            imaginary[first] += sumIm
            real[second] = evenRe + differenceIm
            imaginary[second] = evenIm - differenceRe
            real[fourth] = evenRe - differenceIm
            imaginary[fourth] = evenIm + differenceRe
        }
    }

    private fun turnedReal(index: Int, twiddle: Int): Float =
        real[index] * cosTable[twiddle] - imaginary[index] * sinTable[twiddle]

    private fun turnedImaginary(index: Int, twiddle: Int): Float =
        real[index] * sinTable[twiddle] + imaginary[index] * cosTable[twiddle]

    private companion object {
        fun radicesOf(size: Int): List<Int> {
            require(size >= 2 && size and (size - 1) == 0) { "Size must be a power of two: $size" }
            return buildList {
                var rest = size
                while (rest > 1) {
                    val radix = if (rest % 4 == 0) 4 else 2
                    add(radix)
                    rest /= radix
                }
            }
        }
    }
}
