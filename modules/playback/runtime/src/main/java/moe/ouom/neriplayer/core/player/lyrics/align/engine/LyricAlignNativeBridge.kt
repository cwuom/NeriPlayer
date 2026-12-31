package moe.ouom.neriplayer.core.player.lyrics.align.engine

import moe.ouom.neriplayer.common.logging.NPLogger
import java.nio.ByteBuffer
import java.nio.FloatBuffer

/**
 * 梅尔谱、读音和强制对齐的实现在 lib_neri.so 里
 *
 * 一个句柄同一时刻只能由一个线程使用，只有一首歌例外：可以一个线程送声音，另一个线程取窗口、交结果
 */
internal object LyricAlignNativeBridge {
    /** 与原生层的同名常量一致 */
    const val NO_OFFSET = Int.MIN_VALUE
    const val FAILED = Int.MAX_VALUE

    /** [nextWindow] 没有窗口可给：声音还没到，或者已经听完 */
    const val WAIT_FOR_AUDIO = -1
    const val HEARD_EVERYTHING = -2

    val available: Boolean by lazy {
        try {
            System.loadLibrary("_neri")
            true
        } catch (error: LinkageError) {
            NPLogger.e("LyricAlign", "native library unavailable", error)
            false
        }
    }

    /** [data] 必须是直接缓冲，并且在关闭之前一直有效；内容不对时返回 0 */
    fun openPronunciation(data: ByteBuffer): Long = nativeOpenPronunciation(data)

    fun closePronunciation(handle: Long) = nativeClosePronunciation(handle)

    /** 依次是每个字的符号个数和符号编号 */
    fun pronounce(handle: Long, text: String, unitEnds: IntArray, language: Int): IntArray? =
        nativePronounce(handle, text, unitEnds, language)

    /** 采样率不支持或内存不足时返回 0 */
    fun createSong(sampleRate: Int): Long = nativeCreateSong(sampleRate)

    fun releaseSong(handle: Long) = nativeReleaseSong(handle)

    fun pushAudio(handle: Long, mono: FloatArray, count: Int): Boolean = nativePushAudio(handle, mono, count)

    /** 不等声音送完就开始听；[listeners] 是一共有几个模型来听。在送声音之前调用 */
    fun listenEarly(handle: Long, listeners: Int): Boolean = nativeListenEarly(handle, listeners)

    /** 这个模型下一个该听的窗口，或者 [WAIT_FOR_AUDIO]、[HEARD_EVERYTHING] */
    fun nextWindow(handle: Long, listener: Int): Int = nativeNextWindow(handle, listener)

    /** 声音送完了，返回每个模型要计算几个窗口 */
    fun finishAudio(handle: Long, listeners: Int): Int = nativeFinishAudio(handle, listeners)

    fun readWindow(handle: Long, index: Int, target: FloatBuffer): Boolean = nativeReadWindow(handle, index, target)

    /** 每个模型都按 [nextWindow] 给的顺序交；[voiced] 时每一刻的 [symbols] 个得分后面还有一个数，说的是有没有人在唱 */
    fun storeScores(handle: Long, listener: Int, index: Int, scores: FloatBuffer, symbols: Int, voiced: Boolean): Boolean =
        nativeStoreScores(handle, listener, index, scores, symbols, voiced)

    /** 返回歌词自带时间的整体偏移，或者 [NO_OFFSET]、[FAILED] */
    fun align(
        handle: Long,
        symbols: IntArray,
        unitEnds: IntArray,
        lineEnds: IntArray,
        asides: BooleanArray,
        lineStartMs: IntArray,
        times: IntArray,
        confidence: FloatArray,
        trusted: BooleanArray
    ): Int = nativeAlign(handle, symbols, unitEnds, lineEnds, asides, lineStartMs, times, confidence, trusted)

    @JvmStatic
    private external fun nativeOpenPronunciation(data: ByteBuffer): Long

    @JvmStatic
    private external fun nativeClosePronunciation(handle: Long)

    @JvmStatic
    private external fun nativePronounce(handle: Long, text: String, unitEnds: IntArray, language: Int): IntArray?

    @JvmStatic
    private external fun nativeCreateSong(sampleRate: Int): Long

    @JvmStatic
    private external fun nativeReleaseSong(handle: Long)

    @JvmStatic
    private external fun nativePushAudio(handle: Long, mono: FloatArray, count: Int): Boolean

    @JvmStatic
    private external fun nativeListenEarly(handle: Long, listeners: Int): Boolean

    @JvmStatic
    private external fun nativeNextWindow(handle: Long, listener: Int): Int

    @JvmStatic
    private external fun nativeFinishAudio(handle: Long, listeners: Int): Int

    @JvmStatic
    private external fun nativeReadWindow(handle: Long, index: Int, target: FloatBuffer): Boolean

    @JvmStatic
    private external fun nativeStoreScores(
        handle: Long,
        listener: Int,
        index: Int,
        scores: FloatBuffer,
        symbols: Int,
        voiced: Boolean
    ): Boolean

    @JvmStatic
    private external fun nativeAlign(
        handle: Long,
        symbols: IntArray,
        unitEnds: IntArray,
        lineEnds: IntArray,
        asides: BooleanArray,
        lineStartMs: IntArray,
        times: IntArray,
        confidence: FloatArray,
        trusted: BooleanArray
    ): Int
}
