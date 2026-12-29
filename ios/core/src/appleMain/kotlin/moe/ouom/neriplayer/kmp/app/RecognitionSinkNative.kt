package moe.ouom.neriplayer.kmp.app

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.get

/** 直接收 Swift 那边的缓冲区 */
@OptIn(ExperimentalForeignApi::class)
fun RecognitionSink.hear(samples: CPointer<FloatVar>, count: Int): Boolean = add(FloatArray(count) { samples[it] }, count)
