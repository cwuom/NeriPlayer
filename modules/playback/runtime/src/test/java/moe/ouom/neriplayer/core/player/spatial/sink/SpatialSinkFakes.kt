package moe.ouom.neriplayer.core.player.spatial.sink

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture

/** 假的渲染先攒这么多帧才有输出 */
internal const val HELD = 100

/** 哪些歌有摆法、现在要不要铺开，都由测试说了算 */
@UnstableApi
internal class FakeHost : SpatialSinkHost {
    override var route: SpatialRoute? = SpatialRoute.SYSTEM

    /** 要不要交给系统铺开 */
    var wanted: Boolean
        get() = route != null
        set(value) {
            route = SpatialRoute.SYSTEM.takeIf { value }
        }
    var playable = true
    var instant = true
    var failure: IOException? = null
    val known = mutableSetOf("a", "b")
    val renderers = mutableListOf<FakeRenderer>()
    var refusals = 0
    val fitting = mutableListOf<Boolean>()
    private var waiting: CompletableFuture<SurroundRenderer?>? = null

    override fun onRefused() {
        refusals++
        wanted = false
    }

    override fun canPlay(format: PcmFormat): Boolean = playable

    override fun onSong(fits: Boolean) {
        fitting += fits
    }

    override fun prepare(item: MediaItem, format: PcmFormat, route: SpatialRoute): CompletableFuture<SurroundRenderer?> {
        channels = route.channels
        val future = CompletableFuture<SurroundRenderer?>()
        failure?.let(future::completeExceptionally)
        waiting = future
        name = item.localConfiguration?.tag as String
        if (instant) finishLoading()
        return future
    }

    private var name = ""
    private var channels = 0

    fun finishLoading() {
        waiting?.complete(if (name in known) FakeRenderer(name, channels).also { renderers += it } else null)
    }
}

/** 和真的一样：先攒 [HELD] 帧才有输出，攒满了就不再收 */
@UnstableApi
internal class FakeRenderer(val name: String, override val channels: Int) : SurroundRenderer {
    val starts = mutableListOf<Double>()
    var released = false
    private val held = ArrayDeque<Short>()
    private var ended = false

    override fun start(songSeconds: Double) {
        held.clear()
        ended = false
        starts += songSeconds
    }

    override fun push(input: ByteBuffer): Int {
        val count = minOf(input.remaining() / 4, HELD * 2 - held.size)
        repeat(count) {
            held += input.getShort()
            input.getShort()
        }
        return count
    }

    override fun finish() {
        ended = true
    }

    override fun pull(): ByteBuffer? {
        val count = minOf(if (ended) held.size else held.size - HELD, 64)
        if (count <= 0) return null
        val out = ByteBuffer.allocate(count * channels * 2).order(ByteOrder.nativeOrder())
        repeat(count) {
            out.putShort(held.removeFirst())
            repeat(channels - 1) { out.putShort(0) }
        }
        out.flip()
        return out
    }

    override fun place(map: ByteArray) = Unit

    override fun release() {
        check(!released) { "released twice" }
        released = true
    }
}
