@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial.sink

import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.spatial.SpatialNativeBridge
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val SURROUND_CHANNELS = 6

/** 把一首歌的立体声变成六声道；第 n 帧输出对应第 n 帧输入，要先多喂一小段才有输出 */
internal interface SurroundRenderer {
    /** 从歌的这个位置重新开始，之前喂的都不要了 */
    fun start(songSeconds: Double)

    /** 从 [input] 的当前位置收下若干帧并前移，返回帧数；收不下时返回 0，要先取走一些 */
    fun push(input: ByteBuffer): Int

    /** 后面没有了，剩下的都可以取 */
    fun finish()

    /** 取一块，没有时为空；在下一次调用之前有效，编码和输入相同 */
    fun pull(): ByteBuffer?

    /** 为假时放的多半是另一份录音，这首应该换回立体声 */
    val fits: Boolean

    fun release()
}

/** 只在播放线程上使用；数据在后台线程上读好，播放线程不碰磁盘 */
internal class NativeSurroundRenderer private constructor(private var handle: Long, private val format: PcmFormat) : SurroundRenderer {
    private val output = ByteBuffer.allocateDirect(BLOCK_FRAMES * SURROUND_CHANNELS * format.sampleBytes).order(ByteOrder.nativeOrder())
    private val outputFrameBytes = SURROUND_CHANNELS * format.sampleBytes

    override fun start(songSeconds: Double) = SpatialNativeBridge.nativeRendererStart(handle, songSeconds)

    override fun push(input: ByteBuffer): Int {
        val frames = minOf(input.remaining() / format.frameBytes, BLOCK_FRAMES)
        val taken = SpatialNativeBridge.nativeRendererPush(handle, input, input.position(), frames, format.encoding)
        check(taken >= 0) { "surround renderer refused the input" }
        input.position(input.position() + taken * format.frameBytes)
        return taken
    }

    override fun finish() = SpatialNativeBridge.nativeRendererFinish(handle)

    override fun pull(): ByteBuffer? {
        val frames = SpatialNativeBridge.nativeRendererPull(handle, output, BLOCK_FRAMES, format.encoding)
        check(frames >= 0) { "surround renderer refused the output" }
        if (frames == 0) return null
        output.position(0)
        output.limit(frames * outputFrameBytes)
        return output
    }

    override val fits: Boolean get() = SpatialNativeBridge.nativeRendererFits(handle)

    override fun release() {
        SpatialNativeBridge.nativeRendererRelease(handle)
        handle = 0L
    }

    companion object {
        private const val BLOCK_FRAMES = 1_024

        /**
         * 采样率不支持或者内存不够时为空，数据本身没有问题
         *
         * @throws UnreadablePlacementException 数据损坏，或者不是这一版算法算的
         */
        fun create(map: ByteArray, format: PcmFormat): NativeSurroundRenderer? {
            if (!SpatialNativeBridge.available) return null
            val handle = SpatialNativeBridge.nativeRendererCreate(map, format.sampleRate, BLOCK_FRAMES)
            if (handle == SpatialNativeBridge.UNREADABLE_MAP) throw UnreadablePlacementException()
            if (handle == 0L) return null
            var ready = false
            try {
                return NativeSurroundRenderer(handle, format).also { ready = true }
            } finally {
                if (!ready) SpatialNativeBridge.nativeRendererRelease(handle)
            }
        }
    }
}

private val PcmFormat.sampleBytes: Int get() = frameBytes / channelCount

/** 摆法数据不能用了，要重新算 */
internal class UnreadablePlacementException : IOException("The placement is damaged or from another version")
