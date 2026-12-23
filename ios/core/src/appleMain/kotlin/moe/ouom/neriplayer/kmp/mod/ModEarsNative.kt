@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.kmp.mod

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import platform.posix.memcpy

/** 用过就还，一秒几十次也不会产生垃圾。只有一条线程在写 */
private var room = ByteArray(0)

/** [samples] 是 [count] 个单声道采样 */
fun ModEars.hear(samples: CPointer<FloatVar>, count: Int, sampleRate: Int, timeUs: Long) {
    if (count <= 0) return
    val bytes = count * Float.SIZE_BYTES
    if (room.size < bytes) room = ByteArray(bytes)
    room.usePinned { memcpy(it.addressOf(0), samples, bytes.convert()) }
    write(room, bytes, sampleRate, timeUs)
}

/** 每个点写两个数：现在有多响和刚才的最高处 */
fun ModStrips.copySpectrum(target: CPointer<FloatVar>) {
    for (index in 0 until ModStrips.BANDS) {
        target[index * 2] = strips.bands[index]
        target[index * 2 + 1] = strips.peaks[index]
    }
}

/** 每个点写两个数，后一个总是 0。没有声音时停在一半 */
fun ModStrips.copyWaveform(target: CPointer<FloatVar>) {
    for (index in 0 until ModStrips.POINTS) {
        target[index * 2] = strips.wave[index] * 0.5f + 0.5f
        target[index * 2 + 1] = 0f
    }
}
