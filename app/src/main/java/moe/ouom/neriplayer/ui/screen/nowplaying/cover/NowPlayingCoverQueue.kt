package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.QueuedSong
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.gesture.COVERS_AHEAD
import moe.ouom.neriplayer.ui.playback.gesture.CoverSpot
import moe.ouom.neriplayer.ui.playback.visual.rememberSkippedSongs
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource

/** 摆封面时从播放队列里问的 */
internal interface CoverQueue {
    /** 正在放第几首。它变了歌却可能没有变：同一首歌挨着排了两次 */
    val index: StateFlow<Int>

    /** 和一首歌隔着几首的是哪一首，0 是它自己。没有，或者现在还不知道时是 null */
    fun beside(song: SongItem, distance: Int): QueuedSong?
}

private object PlayerCoverQueue : CoverQueue {
    override val index get() = PlayerScriptPort.queueIndexFlow
    override fun beside(song: SongItem, distance: Int) = PlayerScriptPort.queuedBeside(song, distance)
}

/** 单独拿界面出来测试时换成假的队列 */
internal val LocalCoverQueue = staticCompositionLocalOf<CoverQueue> { PlayerCoverQueue }

/** 摆出来的一首歌。[key] 认封面，同一首歌排了几次都用同一张；[spot] 认它在队列里的哪个位置 */
internal data class SongOnStage(val song: SongItem, val key: String, val spot: CoverSpot)

/** 键是隔着几首，0 是正在放的这首。队列、播放方式、要跳过的歌或者放到第几首变了才重新找 */
@Composable
internal fun rememberSongsAround(song: SongItem?, key: String?): Map<Int, SongOnStage> {
    val source = LocalNowPlayingPlaybackSource.current
    val order = LocalCoverQueue.current
    val queue by source.currentQueueFlow.collectAsStateWithLifecycle()
    val revision by source.currentQueueDisplayRevisionFlow.collectAsStateWithLifecycle()
    val repeat by source.repeatModeFlow.collectAsStateWithLifecycle()
    val shuffled by source.shuffleModeFlow.collectAsStateWithLifecycle()
    val index by order.index.collectAsStateWithLifecycle()
    val edits = remember { QueueEdits() }
    return remember(song, key, order, queue, revision, repeat, shuffled, index, rememberSkippedSongs()) {
        if (song == null || key == null) emptyMap() else songsAround(song, key, order, edits.count(queue))
    }
}

private fun songsAround(song: SongItem, key: String, order: CoverQueue, edits: Int): Map<Int, SongOnStage> {
    fun QueuedSong.spot(key: String) =
        if (entryId != null) CoverSpot(key, entryId) else CoverSpot(key, index?.toString(), edits)

    val around = LinkedHashMap<Int, SongOnStage>()
    around[0] = SongOnStage(song, key, order.beside(song, 0)?.spot(key) ?: CoverSpot(key))
    for (distance in -COVERS_AHEAD..COVERS_AHEAD) {
        if (distance == 0) continue
        val beside = order.beside(song, distance) ?: continue
        val coverKey = beside.song.playbackVisualKeyAliases().firstOrNull() ?: continue
        around[distance] = SongOnStage(beside.song, coverKey, beside.spot(coverKey))
    }
    return around
}

/** 队列改过几次。改过以后同一首歌的序号会变，那不是换了歌 */
private class QueueEdits {
    private var last: List<SongItem>? = null
    private var count = 0

    fun count(queue: List<SongItem>): Int {
        if (queue !== last) {
            last = queue
            count++
        }
        return count
    }
}
