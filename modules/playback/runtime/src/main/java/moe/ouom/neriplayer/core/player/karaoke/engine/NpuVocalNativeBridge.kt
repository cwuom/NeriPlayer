package moe.ouom.neriplayer.core.player.karaoke.engine

import java.io.File
import java.nio.FloatBuffer

/**
 * 在 NPU 上计算模型的网络部分，实现在联网下载的 libnvsnpu.so 里
 * 使用前必须先由 KaraokeNpuRuntime 校验并载入；句柄只在推理线程上使用
 */
internal object NpuVocalNativeBridge {
    /** 返回 0 表示打不开，原因在系统日志里 */
    fun open(directory: File, model: File, bins: Int, frames: Int): Long =
        nativeOpen(directory.absolutePath, model.absolutePath, bins, frames)

    fun run(handle: Long, input: FloatBuffer, output: FloatBuffer): Boolean = nativeRun(handle, input, output)

    fun close(handle: Long) {
        if (handle != 0L) nativeClose(handle)
    }

    @JvmStatic
    private external fun nativeOpen(directory: String, model: String, bins: Int, frames: Int): Long

    @JvmStatic
    private external fun nativeRun(handle: Long, input: FloatBuffer, output: FloatBuffer): Boolean

    @JvmStatic
    private external fun nativeClose(handle: Long)
}
