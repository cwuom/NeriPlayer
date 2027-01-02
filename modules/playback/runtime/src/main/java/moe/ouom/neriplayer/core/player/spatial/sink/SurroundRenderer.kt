@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial.sink

import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.spatial.SpatialNativeBridge
import moe.ouom.neriplayer.core.player.spatial.values
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/** 把一首歌的立体声按摆法铺开；第 n 帧输出对应第 n 帧输入，要先多喂一小段才有输出 */
internal interface SurroundRenderer {
    /** 输出几个声道 */
    val channels: Int

    /** 从歌的这个位置重新开始，之前喂的都不要了 */
    fun start(songSeconds: Double)

    /** 从 [input] 的当前位置收下若干帧并前移，返回帧数；收不下时返回 0，要先取走一些 */
    fun push(input: ByteBuffer): Int

    /** 后面没有了，剩下的都可以取 */
    fun finish()

    /** 取一块，没有时为空；在下一次调用之前有效，编码和输入相同 */
    fun pull(): ByteBuffer?

    /**
     * 没有摆法就开始放的，半途换上 [map]，约半秒慢慢过渡。可以在后台线程上调用，关掉以后再来的不理会
     *
     * @throws UnreadablePlacementException 数据损坏，或者不是这一版算法算的
     */
    fun place(map: ByteArray)

    fun release()
}

/** 除了 [place] 都只在播放线程上使用；数据在后台线程上读好，播放线程不碰磁盘 */
internal class NativeSurroundRenderer private constructor(
    private var handle: Long,
    private val format: PcmFormat,
    override val channels: Int,
    private val route: SpatialRoute,
    /** 现在的个人设置，没改过时每次都是同一个 */
    private val taste: () -> SpatialTaste,
    /** 接着的耳机校准过的结果，没换时每次都是同一份 */
    private val ears: () -> List<Float>?
) : SurroundRenderer {
    private var applied: SpatialTaste? = null
    private var heard: List<Float>? = null
    private val output = ByteBuffer.allocateDirect(BLOCK_FRAMES * channels * format.sampleBytes).order(ByteOrder.nativeOrder())
    private val outputFrameBytes = channels * format.sampleBytes

    /** 后台读好、等播放线程来取的摆法；关掉以后一直是 [CLOSED] */
    private val waiting = AtomicLong(NOTHING)

    override fun place(map: ByteArray) {
        val placement = SpatialNativeBridge.nativePlacementOpen(map)
        if (placement == NOTHING) throw UnreadablePlacementException()
        if (!waiting.compareAndSet(NOTHING, placement)) SpatialNativeBridge.nativePlacementRelease(placement)
    }

    private fun pickUpPlacement() {
        if (waiting.get() == NOTHING) return
        val placement = waiting.getAndSet(NOTHING)
        SpatialNativeBridge.nativeRendererPlace(handle, placement)
        SpatialNativeBridge.nativePlacementRelease(placement)
    }

    override fun start(songSeconds: Double) {
        season()
        SpatialNativeBridge.nativeRendererStart(handle, songSeconds)
    }

    private fun season() {
        val now = taste()
        val measured = if (route == SpatialRoute.SYSTEM) ears() else null
        val swapped = measured !== heard
        if (swapped) {
            heard = measured
            SpatialNativeBridge.nativeRendererHear(handle, measured?.toFloatArray())
        }
        if (now === applied && !swapped) return
        applied = now
        SpatialNativeBridge.nativeRendererSeason(handle, now.heardBy(route, calibrated = measured != null).values())
    }

    override fun push(input: ByteBuffer): Int {
        pickUpPlacement()
        season()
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

    override fun release() {
        val placement = waiting.getAndSet(CLOSED)
        if (placement != CLOSED) SpatialNativeBridge.nativePlacementRelease(placement)
        SpatialNativeBridge.nativeRendererRelease(handle)
        handle = 0L
    }

    companion object {
        private const val BLOCK_FRAMES = 1_024
        private const val NOTHING = 0L
        private const val CLOSED = -1L

        /**
         * [map] 为空时左右原样铺开。采样率不支持或者内存不够时返回空，数据本身没有问题
         *
         * @throws UnreadablePlacementException 数据损坏，或者不是这一版算法算的
         */
        fun create(
            map: ByteArray?, format: PcmFormat, route: SpatialRoute, taste: () -> SpatialTaste, ears: () -> List<Float>?
        ): NativeSurroundRenderer? {
            if (!SpatialNativeBridge.available) return null
            val handle = SpatialNativeBridge.nativeRendererCreate(map, format.sampleRate, BLOCK_FRAMES, route == SpatialRoute.APP)
            if (handle == SpatialNativeBridge.UNREADABLE_MAP) throw UnreadablePlacementException()
            if (handle == 0L) return null
            var ready = false
            try {
                return NativeSurroundRenderer(handle, format, route.channels, route, taste, ears).also { ready = true }
            } finally {
                if (!ready) SpatialNativeBridge.nativeRendererRelease(handle)
            }
        }
    }
}

/** 由应用渲染时知道声音会变成什么样，音色总是补足的；交给系统而耳机没校准过，就不知道该补什么，一点都不补 */
internal fun SpatialTaste.heardBy(route: SpatialRoute, calibrated: Boolean): SpatialTaste = when {
    route == SpatialRoute.APP -> copy(tone = 1f)
    calibrated -> this
    else -> copy(tone = 0f)
}

internal object NativePlacement {
    /** 原曲本来就宽，选自动时原样铺开；认不出这份摆法时为空 */
    fun isWide(map: ByteArray): Boolean? {
        val placement = SpatialNativeBridge.nativePlacementOpen(map)
        if (placement == 0L) return null
        try {
            return SpatialNativeBridge.nativePlacementIsWide(placement)
        } finally {
            SpatialNativeBridge.nativePlacementRelease(placement)
        }
    }
}

private val PcmFormat.sampleBytes: Int get() = frameBytes / channelCount

/** 摆法数据不能用了，要重新算 */
internal class UnreadablePlacementException : IOException("The placement is damaged or from another version")
