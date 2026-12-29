package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.data.model.stableKey

import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot

/** 换回去以后的队列 [songs]，以及现在排第几的那首换到了 [positions] 的哪个位置 */
internal class ReorderedQueue(val songs: List<SongItem>, val positions: IntArray)

internal fun reorderQueueSongsPreservingLatestMetadata(
    currentQueue: List<SongItem>,
    requestedQueue: List<SongItem>,
    identity: QueueSongIdentity
): List<SongItem>? = reorderQueue(currentQueue, requestedQueue, start = 0, identity)?.songs

/**
 * 队列和随机播放前的 [restorePlaylist] 是分开存的，读回来以后同一首歌的几份只能比内容，在播的那份一补上时长就会对错
 *
 * 换成队列里的同一批对象，之后就认得出每一份。对不上时原样返回
 */
fun PlayerQueueSnapshot.sharingSongs(restorePlaylist: List<SongItem>, start: Int, identity: QueueSongIdentity): List<SongItem> =
    reorderQueue(playlist, restorePlaylist, start, identity)?.songs ?: restorePlaylist

/** [start] 是 [requestedQueue] 里开始随机时在播的位置，同一首歌排了几次又分不清时从它开始对应 */
internal fun reorderQueue(
    currentQueue: List<SongItem>,
    requestedQueue: List<SongItem>,
    start: Int,
    identity: QueueSongIdentity
): ReorderedQueue? {
    if (requestedQueue.size != currentQueue.size) return null
    val currentByKey = currentQueue.withIndex().groupBy { identity.stableKey(it.value) }
    val requestedByKey = requestedQueue.withIndex().groupBy { identity.stableKey(it.value) }
    val positions = IntArray(currentQueue.size)
    currentByKey.forEach { (key, copies) ->
        val places = requestedByKey[key]?.takeIf { it.size == copies.size } ?: return null
        val pairs = pairCopies(copies, places, start)
        if (pairs.guessed) return null
        pairs.places.forEach { (from, to) -> positions[from] = to }
    }
    val reordered = arrayOfNulls<SongItem>(currentQueue.size)
    positions.forEachIndexed { from, to -> reordered[to] = currentQueue[from] }
    return ReorderedQueue(reordered.map { checkNotNull(it) }, positions)
}
