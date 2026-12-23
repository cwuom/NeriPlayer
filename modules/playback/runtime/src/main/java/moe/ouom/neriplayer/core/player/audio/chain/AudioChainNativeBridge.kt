package moe.ouom.neriplayer.core.player.audio.chain

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.data.model.playback.chain.AudioNodeKind
import java.nio.ByteBuffer

internal const val AUDIO_CHAIN_STATUS_IDLE = 1
internal const val AUDIO_CHAIN_STATUS_RETIRED = 16
internal const val AUDIO_CHAIN_STATS_LENGTH = 4

/**
 * native 里有两样东西：引擎只归播放线程；效果链在后台建好，交出去以后就归引擎，换下来再还回来
 *
 * 句柄就是指针，用完必须还，还了就不能再碰
 */
internal interface AudioChainNative {
    /** 库在不在、两边的表对不对得上 */
    val available: Boolean

    /** 建不出来时返回 0：太占内存，或者这种格式不行 */
    fun build(layout: FloatArray, sampleRate: Int, channelCount: Int): Long
    fun free(program: Long)
    fun create(): Long
    fun release(engine: Long)
    fun configure(engine: Long, sampleRate: Int, channelCount: Int, encoding: Int): Boolean

    /** [program] 为 0 表示退回原来的声音。返回真以后 [program] 归引擎 */
    fun install(engine: Long, program: Long, smooth: Boolean): Boolean
    fun takeRetired(engine: Long): Long
    fun setParams(engine: Long, layout: FloatArray): Boolean
    fun reset(engine: Long)
    fun process(engine: Long, input: ByteBuffer, inputOffset: Int, output: ByteBuffer, outputOffset: Int, size: Int): Int
    fun readStats(engine: Long, output: LongArray)
}

internal object AudioChainNativeBridge : AudioChainNative {
    private const val TAG = "NERI-AudioChain"

    override val available: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        try {
            System.loadLibrary("_neri")
            val expected = AudioNodeKind.entries.size or (AudioChainPlan.STRIDE shl 8) or (AudioChainPlan.MAX_NODES shl 16)
            val layout = nativeLayout()
            if (layout != expected) NPLogger.e(TAG, "layout mismatch: native=$layout kotlin=$expected")
            layout == expected
        } catch (error: LinkageError) {
            NPLogger.e(TAG, "native library unavailable", error)
            false
        }
    }

    // 没有引擎和建好的链就不会走到别的方法，所以只在这两处查
    override fun create(): Long = if (available) nativeCreate() else 0L
    override fun build(layout: FloatArray, sampleRate: Int, channelCount: Int): Long =
        if (available) nativeBuild(layout, sampleRate, channelCount) else 0L

    override fun free(program: Long) = nativeFree(program)
    override fun release(engine: Long) = nativeRelease(engine)
    override fun configure(engine: Long, sampleRate: Int, channelCount: Int, encoding: Int): Boolean =
        nativeConfigure(engine, sampleRate, channelCount, encoding)

    override fun install(engine: Long, program: Long, smooth: Boolean): Boolean = nativeInstall(engine, program, smooth)
    override fun takeRetired(engine: Long): Long = nativeTakeRetired(engine)
    override fun setParams(engine: Long, layout: FloatArray): Boolean = nativeSetParams(engine, layout)
    override fun reset(engine: Long) = nativeReset(engine)
    override fun process(
        engine: Long, input: ByteBuffer, inputOffset: Int, output: ByteBuffer, outputOffset: Int, size: Int
    ): Int = nativeProcess(engine, input, inputOffset, output, outputOffset, size)

    override fun readStats(engine: Long, output: LongArray) = nativeReadStats(engine, output)

    @JvmStatic
    private external fun nativeLayout(): Int

    @JvmStatic
    private external fun nativeBuild(layout: FloatArray, sampleRate: Int, channelCount: Int): Long

    @JvmStatic
    private external fun nativeFree(program: Long)

    @JvmStatic
    private external fun nativeCreate(): Long

    @JvmStatic
    private external fun nativeRelease(engine: Long)

    @JvmStatic
    private external fun nativeConfigure(engine: Long, sampleRate: Int, channelCount: Int, encoding: Int): Boolean

    @JvmStatic
    private external fun nativeInstall(engine: Long, program: Long, smooth: Boolean): Boolean

    @JvmStatic
    private external fun nativeTakeRetired(engine: Long): Long

    @JvmStatic
    private external fun nativeSetParams(engine: Long, layout: FloatArray): Boolean

    @JvmStatic
    private external fun nativeReset(engine: Long)

    @JvmStatic
    private external fun nativeProcess(
        engine: Long, input: ByteBuffer, inputOffset: Int, output: ByteBuffer, outputOffset: Int, size: Int
    ): Int

    @JvmStatic
    private external fun nativeReadStats(engine: Long, output: LongArray)
}
