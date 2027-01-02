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
    override var wanted = true
    var playable = true
    var instant = true
    var failure: IOException? = null
    val known = mutableSetOf("a", "b")
    val renderers = mutableListOf<FakeRenderer>()
    var refusals = 0
    private var waiting: CompletableFuture<SurroundRenderer?>? = null

    override fun onRefused() {
        refusals++
        wanted = false
    }

    override fun canPlay(format: PcmFormat): Boolean = playable

    override fun prepare(item: MediaItem, format: PcmFormat): CompletableFuture<SurroundRenderer?> {
        val future = CompletableFuture<SurroundRenderer?>()
        failure?.let(future::completeExceptionally)
        waiting = future
        name = item.localConfiguration?.tag as String
        if (instant) finishLoading()
        return future
    }

    private var name = ""

    fun finishLoading() {
        waiting?.complete(if (name in known) FakeRenderer(name).also { renderers += it } else null)
    }
}

/** 和真的一样：先攒 [HELD] 帧才有输出，攒满了就不再收 */
@UnstableApi
internal class FakeRenderer(val name: String) : SurroundRenderer {
    val starts = mutableListOf<Double>()
    var released = false
    override var fits = true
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
        val out = ByteBuffer.allocate(count * SURROUND_CHANNELS * 2).order(ByteOrder.nativeOrder())
        repeat(count) {
            out.putShort(held.removeFirst())
            repeat(SURROUND_CHANNELS - 1) { out.putShort(0) }
        }
        out.flip()
        return out
    }

    override fun release() {
        check(!released) { "released twice" }
        released = true
    }
}
