package moe.ouom.neriplayer.core.player.karaoke.engine

import java.io.File
import java.nio.FloatBuffer
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorRuntime
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator

/**
 * 在加速处理器上计算模型的网络部分，实现在联网下载的运行库里
 * 使用前必须先由 KaraokeAcceleratorLoader 校验并载入；句柄只在推理线程上使用
 */
internal interface VocalNetworkBridge {
    /** 返回 0 表示打不开，原因在系统日志里 */
    fun open(directory: File, model: File, bins: Int, frames: Int): Long

    fun run(handle: Long, input: FloatBuffer, output: FloatBuffer): Boolean

    fun close(handle: Long)

    companion object {
        fun of(runtime: KaraokeAcceleratorRuntime): VocalNetworkBridge = when (runtime.accelerator) {
            KaraokeAccelerator.NPU -> if (runtime.firstGeneration) NpuVocalNativeBridge else NpuNetworkNativeBridge
            KaraokeAccelerator.GPU -> if (runtime.firstGeneration) GpuVocalNativeBridge else GpuNetworkNativeBridge
        }
    }
}
