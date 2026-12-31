package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.common.logging.NPLogger
import java.nio.ByteBuffer

/** 空间音频的分析和渲染，实现在 lib_neri.so 里；同一个句柄不能被多个线程同时使用 */
internal object SpatialNativeBridge {
    private const val TAG = "SpatialAudio"

    val available: Boolean by lazy {
        try {
            System.loadLibrary("_neri")
            true
        } catch (error: LinkageError) {
            NPLogger.e(TAG, "native library unavailable", error)
            false
        }
    }

    /** 返回 0 表示采样率不支持或者内存不够 */
    @JvmStatic
    external fun nativeAnalysisCreate(sampleRate: Int): Long

    @JvmStatic
    external fun nativeAnalysisRelease(handle: Long)

    /** [mix] 和 [voice] 都是立体声交错，从同一个位置取同样多的帧 */
    @JvmStatic
    external fun nativeAnalysisPush(handle: Long, mix: FloatArray, voice: FloatArray, offsetFrames: Int, frames: Int): Boolean

    /** 没有声音时为空；[keeps] 的第一个写入这首歌放出来会不会比原来差 */
    @JvmStatic
    external fun nativeAnalysisFinish(handle: Long, keeps: BooleanArray): ByteArray?

    /** [nativeRendererCreate] 认不出这份摆法：损坏了，或者不是这一版算法算的 */
    const val UNREADABLE_MAP = -1L

    /** 返回 0 表示采样率不支持或者内存不够，返回 [UNREADABLE_MAP] 表示数据不能用 */
    @JvmStatic
    external fun nativeRendererCreate(map: ByteArray, sampleRate: Int, maxFrames: Int): Long

    @JvmStatic
    external fun nativeRendererRelease(handle: Long)

    @JvmStatic
    external fun nativeRendererStart(handle: Long, songSeconds: Double)

    /** 连着约 10 秒都和摆法对不上时返回假 */
    @JvmStatic
    external fun nativeRendererFits(handle: Long): Boolean

    /** 返回收下的帧数，负数表示参数不对 */
    @JvmStatic
    external fun nativeRendererPush(handle: Long, input: ByteBuffer, offset: Int, frames: Int, encoding: Int): Int

    @JvmStatic
    external fun nativeRendererFinish(handle: Long)

    /** 返回从缓冲开头写了多少帧，六声道交错 */
    @JvmStatic
    external fun nativeRendererPull(handle: Long, output: ByteBuffer, frames: Int, encoding: Int): Int
}
