package moe.ouom.neriplayer.core.player.spatial

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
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
    /** 这首歌存着的结果坏了，已经删掉 */
    private val onDamaged: (song: String) -> Unit,
    private val createRenderer: (ByteArray, PcmFormat) -> SurroundRenderer?
) : SpatialSinkHost {
    /** 系统说能放、实际却打不开的是第几次连接；重新接上耳机以前不再试，免得每次恢复播放又失败 */
    @Volatile
    private var refusedConnection = NONE

    /** 这次接上的耳机，系统说能放却打不开 */
    val refused: Boolean get() = refusedConnection == output.disconnections

    override val wanted: Boolean
        get() = output.ready && !refused && allowed()

    override fun onRefused() {
        refusedConnection = output.disconnections
    }

    /** 用户关掉再打开，就是想再试一次 */
    fun tryAgain() {
        refusedConnection = NONE
    }

    override fun canPlay(format: PcmFormat): Boolean = output.canPlay(format)

    override fun prepare(item: MediaItem, format: PcmFormat): CompletableFuture<SurroundRenderer?> {
        val recording = item.localConfiguration?.tag as? PlayingRecording ?: return CompletableFuture.completedFuture(null)
        return CompletableFuture.supplyAsync({ open(recording, format) }, executor)
    }

    private fun open(recording: PlayingRecording, format: PcmFormat): SurroundRenderer? {
        val identity = runBlocking { recording.identity() } ?: return null
        val map = store.read(identity) as? SpatialResult.Map ?: return null
        return try {
            createRenderer(map.data, format).also {
                NPLogger.i(TAG, "placement ${if (it == null) "not usable now" else "ready"}: ${map.data.size / BYTES_PER_KB} KB, sampleRate=${format.sampleRate}")
            }
        } catch (error: UnreadablePlacementException) {
            NPLogger.w(TAG, "placement has to be made again", error)
            store.forget(identity)
            recording.song?.let(onDamaged)
            null
        }
    }

    private companion object {
        const val TAG = "SpatialAudio"
        const val NONE = -1
        const val BYTES_PER_KB = 1_024
    }
}
