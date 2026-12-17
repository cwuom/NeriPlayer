package moe.ouom.neriplayer.core.player.karaoke.engine

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import java.nio.FloatBuffer

/**
 * 推理窗口的 STFT 前后处理，实现在 lib_neri.so 里；句柄只在推理线程上使用
 * 原生层按 float 直接读写频谱的内存，所以这里只接受 float 缓冲
 */
internal object VocalWindowNativeBridge {
    private const val TAG = "NERI-Karaoke"

    @Volatile
    private var libraryReady = false

    @Volatile
    private var loadAttempted = false

    fun ensureLoaded(): Boolean {
        if (libraryReady) return true
        if (loadAttempted) return false
        synchronized(this) {
            if (libraryReady) return true
            if (loadAttempted) return false
            loadAttempted = true
            libraryReady = try {
                System.loadLibrary("_neri")
                true
            } catch (error: LinkageError) {
                NPLogger.e(TAG, "native library unavailable", error)
                false
            }
            return libraryReady
        }
    }

    /** 返回 0 表示创建失败 */
    fun create(layout: KaraokeStftLayout): Long {
        if (!layout.isUsable || !ensureLoaded()) return 0L
        return nativeCreate(layout.fftSize, layout.hop, layout.bins, layout.frames)
    }

    fun release(handle: Long) {
        if (handle != 0L) nativeRelease(handle)
    }

    fun analyze(handle: Long, pcm: FloatArray, gain: Float, spectrum: FloatBuffer): Boolean =
        nativeAnalyze(handle, pcm, gain, spectrum)

    fun synthesize(handle: Long, spectrum: FloatBuffer, scale: Float, pcm: FloatArray): Boolean =
        nativeSynthesize(handle, spectrum, scale, pcm)

    @JvmStatic
    private external fun nativeCreate(fftSize: Int, hop: Int, bins: Int, frames: Int): Long

    @JvmStatic
    private external fun nativeRelease(handle: Long)

    @JvmStatic
    private external fun nativeAnalyze(handle: Long, pcm: FloatArray, gain: Float, spectrum: FloatBuffer): Boolean

    @JvmStatic
    private external fun nativeSynthesize(handle: Long, spectrum: FloatBuffer, scale: Float, pcm: FloatArray): Boolean
}
