package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import java.nio.ByteBuffer
import java.util.function.BooleanSupplier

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

    /** [network] 是认乐器的模型文件，用 [lanes] 个线程算；返回 0 表示采样率不支持、文件损坏或者内存不够 */
    @JvmStatic
    external fun nativeAnalysisCreate(sampleRate: Int, network: ByteArray, lanes: Int): Long

    @JvmStatic
    external fun nativeAnalysisRelease(handle: Long)

    @JvmStatic
    external fun nativeAnalysisPush(handle: Long, left: FloatArray, right: FloatArray, frames: Int): Boolean

    /** 把剩下的算完。没有声音，或者 [mayContinue] 中途返回假时为空，它只在调用的线程上被问到 */
    @JvmStatic
    external fun nativeAnalysisFinish(handle: Long, mayContinue: BooleanSupplier): ByteArray?

    /** [nativeRendererCreate] 认不出这份摆法：损坏了，或者不是这一版算法算的 */
    const val UNREADABLE_MAP = -1L

    /** [map] 为空时左右原样铺开；[forEars] 时直接渲染成耳机用的双声道。返回 0 表示采样率不支持或者内存不够，返回 [UNREADABLE_MAP] 表示数据不能用 */
    @JvmStatic
    external fun nativeRendererCreate(map: ByteArray?, sampleRate: Int, maxFrames: Int, forEars: Boolean): Long

    @JvmStatic
    external fun nativeRendererRelease(handle: Long)

    @JvmStatic
    external fun nativeRendererStart(handle: Long, songSeconds: Double)

    /** 读好一份摆法，等着放进渲染或者拿来看；返回 0 表示数据不能用。用完要 [nativePlacementRelease] */
    @JvmStatic
    external fun nativePlacementOpen(map: ByteArray): Long

    @JvmStatic
    external fun nativePlacementRelease(handle: Long)

    /** 这首歌原本就宽，选自动时原样铺开 */
    @JvmStatic
    external fun nativePlacementIsWide(handle: Long): Boolean

    /** 给没有摆法就开始放的渲染换上摆法，约半秒慢慢过渡；已经有摆法时返回假。[placement] 仍归调用方 */
    @JvmStatic
    external fun nativeRendererPlace(handle: Long, placement: Long): Boolean

    /** 换一套个人设置，顺序见 [values] */
    @JvmStatic
    external fun nativeRendererSeason(handle: Long, values: FloatArray)

    /** 按耳机校准的结果补音色；给空的就是没校准过。只对交给系统渲染的有用 */
    @JvmStatic
    external fun nativeRendererHear(handle: Long, ears: FloatArray?)

    /** 让人自己调头的大小时放的声音：左耳边一下一下的沙沙声，左右交错，首尾相接；[frames] 是 2 的幂 */
    @JvmStatic
    external fun nativeBesideEar(size: Double, frames: Int, sampleRate: Int): FloatArray?

    /** 一份校准结果核心库认不认 */
    @JvmStatic
    external fun nativeEarsUsable(ears: FloatArray): Boolean

    /** 三个 48 kHz 的 WAV 文件：原始立体声、摆好位置的、再加房间反射的。[stereo] 左右交错，从歌的 [songSeconds] 秒开始，开头 [leadSeconds] 秒只用来热身 */
    @JvmStatic
    external fun nativeTakes(
        map: ByteArray, stereo: FloatArray, frames: Int, sampleRate: Int, songSeconds: Double, leadSeconds: Double
    ): Array<ByteArray>?

    /** 返回收下的帧数，负数表示参数不对 */
    @JvmStatic
    external fun nativeRendererPush(handle: Long, input: ByteBuffer, offset: Int, frames: Int, encoding: Int): Int

    @JvmStatic
    external fun nativeRendererFinish(handle: Long)

    /** 返回从缓冲开头写了多少帧，各声道交错 */
    @JvmStatic
    external fun nativeRendererPull(handle: Long, output: ByteBuffer, frames: Int, encoding: Int): Int
}

/** 交给核心库的顺序，两边要一起改 */
internal fun SpatialTaste.values(): FloatArray = floatArrayOf(
    way.ordinal.toFloat(), if (calibrate) 1f else 0f, voice, drums, bass, others, low, high, centre, behind, drumsBehind, open, tone, balance, room, head
)
