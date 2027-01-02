package moe.ouom.neriplayer.core.player.spatial

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialRoute
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialSinkHost
import moe.ouom.neriplayer.core.player.spatial.sink.SurroundRenderer
import moe.ouom.neriplayer.core.player.spatial.sink.UnreadablePlacementException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** 播放时找出这首歌的摆法，备好渲染 */
@UnstableApi
internal class SpatialPlayback(
    private val store: SpatialMapStore,
    private val output: SpatialOutput,
    private val executor: Executor,
    /** 开关开着，而且正在用的功能都不冲突 */
    private val allowed: () -> Boolean,
    /** 用户选了由应用渲染 */
    private val rendersInApp: () -> Boolean,
    /** 这首歌存着的结果坏了，已经删掉 */
    private val onDamaged: (song: String) -> Unit,
    /** 没有摆法时左右原样铺开 */
    private val createRenderer: (ByteArray?, PcmFormat, SpatialRoute) -> SurroundRenderer?
) : SpatialSinkHost {
    /** 系统说能放、实际却打不开的是第几次连接；重新接上耳机以前不再试，免得每次恢复播放又失败 */
    private val refusedConnection = MutableStateFlow(NONE)

    /** 这次接上的耳机，系统说能放却打不开 */
    val refused: Boolean get() = refusedConnection.value == output.disconnections.value

    /** 系统现在真的放得出来。断开后马上又接上时，[SpatialOutput.state] 看不出变化，所以也看断开过几次 */
    val systemPlays: Flow<Boolean>
        get() = combine(output.state, output.disconnections, refusedConnection) { ready, _, _ -> ready && !refused }.distinctUntilChanged()

    private val mutableFits = MutableStateFlow(true)

    /** 正在放的这首是能铺开的立体声，不是单声道一类的 */
    val fits: StateFlow<Boolean> = mutableFits.asStateFlow()

    /** 没有摆法就开始放的，最近的排在最后；只在 [executor] 上读写 */
    private val unplaced = ArrayDeque<Unplaced>()

    private class Unplaced(val identity: String, val renderer: SurroundRenderer)

    override val route: SpatialRoute?
        get() = when {
            !allowed() -> null
            rendersInApp() -> SpatialRoute.APP
            output.ready && !refused -> SpatialRoute.SYSTEM
            else -> null
        }

    override fun onRefused() {
        refusedConnection.value = output.disconnections.value
    }

    /** 用户关掉再打开，就是想再试一次 */
    fun tryAgain() {
        refusedConnection.value = NONE
    }

    override fun canPlay(format: PcmFormat): Boolean = output.canPlay(format)

    override fun onSong(fits: Boolean) {
        mutableFits.value = fits
    }

    override fun prepare(item: MediaItem, format: PcmFormat, route: SpatialRoute): CompletableFuture<SurroundRenderer?> {
        val recording = item.localConfiguration?.tag as? PlayingRecording
        return CompletableFuture.supplyAsync({ open(recording, format, route) }, executor)
    }

    /** 这份录音的摆法刚算好：正在放的当场换上，不用重新开始 */
    fun placed(identity: String) = executor.execute {
        val waiting = unplaced.filter { it.identity == identity }
        unplaced.removeAll(waiting)
        val map = if (waiting.isEmpty()) null else store.read(identity)
        if (map != null) place(map, waiting)
    }

    private fun place(map: ByteArray, waiting: List<Unplaced>) = try {
        waiting.forEach { it.renderer.place(map) }
        NPLogger.i(TAG, "placement of ${map.size / BYTES_PER_KB} KB handed over while playing")
    } catch (error: UnreadablePlacementException) {
        // 刚存好就读不出来；留着也没用，下次重新算
        NPLogger.w(TAG, "new placement is unreadable", error)
        store.forget(waiting.first().identity)
    }

    private fun open(recording: PlayingRecording?, format: PcmFormat, route: SpatialRoute): SurroundRenderer? {
        val identity = recording?.let { runBlocking { it.identity() } }
        val opened = create(identity, recording?.song, format, route)
        NPLogger.i(
            TAG,
            "renderer ${if (opened.renderer == null) "not usable now" else "ready"}: placement ${opened.placementBytes / BYTES_PER_KB} KB, " +
                "sampleRate=${format.sampleRate}, route=$route"
        )
        if (opened.placementBytes == 0) awaitPlacement(identity, opened.renderer)
        return opened.renderer
    }

    private class Opened(val renderer: SurroundRenderer?, val placementBytes: Int)

    private fun create(identity: String?, song: String?, format: PcmFormat, route: SpatialRoute): Opened {
        val map = identity?.let(store::read)
        if (map != null) {
            try {
                return Opened(createRenderer(map, format, route), map.size)
            } catch (error: UnreadablePlacementException) {
                NPLogger.w(TAG, "placement has to be made again", error)
                store.forget(identity)
                song?.let(onDamaged)
            }
        }
        return Opened(createRenderer(null, format, route), placementBytes = 0)
    }

    /** 读和登记都在同一条线程上，中间刚算好的也不会漏掉 */
    private fun awaitPlacement(identity: String?, renderer: SurroundRenderer?) {
        if (identity == null || renderer == null) return
        unplaced += Unplaced(identity, renderer)
        if (unplaced.size > MOST_UNPLACED) unplaced.removeFirst()
    }

    private companion object {
        const val TAG = "SpatialAudio"
        const val NONE = -1
        const val BYTES_PER_KB = 1_024

        /** 正在放的和接着要放的 */
        const val MOST_UNPLACED = 2
    }
}
