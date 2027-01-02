package moe.ouom.neriplayer.core.player.karaoke.engine

import java.io.File
import java.nio.FloatBuffer

/** 第一代运行库的入口，只给已经装着它的手机用。实现在 libnvsgpu.so 里，走手机自带的 OpenCL；类名和方法名由它按名字查找，改名要连同运行库一起改 */
internal object GpuVocalNativeBridge : VocalNetworkBridge {
    override fun open(directory: File, model: File, bins: Int, frames: Int): Long =
        nativeOpen(directory.absolutePath, model.absolutePath, bins, frames)

    override fun run(handle: Long, input: FloatBuffer, output: FloatBuffer): Boolean = nativeRun(handle, input, output)

    override fun close(handle: Long) {
        if (handle != 0L) nativeClose(handle)
    }

    @JvmStatic
    private external fun nativeOpen(directory: String, model: String, bins: Int, frames: Int): Long

    @JvmStatic
    private external fun nativeRun(handle: Long, input: FloatBuffer, output: FloatBuffer): Boolean

    @JvmStatic
    private external fun nativeClose(handle: Long)
}

/** 实现在 libnvsgpu.so 里，走手机自带的 OpenCL；类名和方法名由它按名字查找，改名要连同运行库一起改 */
internal object GpuNetworkNativeBridge : VocalNetworkBridge {
    override fun open(directory: File, model: File, bins: Int, frames: Int): Long =
        nativeOpen(directory.absolutePath, model.absolutePath, bins, frames)

    override fun run(handle: Long, input: FloatBuffer, output: FloatBuffer): Boolean = nativeRun(handle, input, output)

    override fun close(handle: Long) {
        if (handle != 0L) nativeClose(handle)
    }

    @JvmStatic
    private external fun nativeOpen(directory: String, model: String, bins: Int, frames: Int): Long

    @JvmStatic
    private external fun nativeRun(handle: Long, input: FloatBuffer, output: FloatBuffer): Boolean

    @JvmStatic
    private external fun nativeClose(handle: Long)
}
