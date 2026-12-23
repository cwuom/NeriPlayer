package moe.ouom.neriplayer.kmp.insight

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.get

/** [samples] 按帧交错存放，每帧 [channels] 个采样，只看前两个声道 */
@OptIn(ExperimentalForeignApi::class)
fun AudioAnalysis.push(samples: CPointer<FloatVar>, channels: Int, frames: Int) {
    val right = if (channels > 1) 1 else 0
    push(frames, { samples[it * channels] }, { samples[it * channels + right] })
}
