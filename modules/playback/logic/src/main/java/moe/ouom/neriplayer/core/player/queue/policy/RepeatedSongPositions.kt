package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot

/**
 * 在播的 [song] 在随机播放前的 [restorePlaylist] 里排第几，没有这首歌时是 null
 *
 * 同一首歌排了几次时，随机后分不清哪一份原来在哪，所以按先后对应：队列里的第一份对应开始随机时在播的
 * [start]，后面几份依次往下数，数完再从头接着数。只看现在的位置，不看怎么换过来的，来回换歌结果都一样
 */
fun PlayerQueueSnapshot.positionBeforeShuffle(
    restorePlaylist: List<SongItem>,
    start: Int,
    song: SongItem?,
    sameSong: (SongItem, SongItem) -> Boolean
): Int? = song?.let { copyPosition(restorePlaylist, start, it, sameSong, direction = 1) }

/** [positionBeforeShuffle] 反过来算：知道在播的这一份原来在 [position]，求开始随机时在播的是哪一份 */
fun PlayerQueueSnapshot.positionAtShuffleStart(
    restorePlaylist: List<SongItem>,
    position: Int,
    sameSong: (SongItem, SongItem) -> Boolean
): Int {
    val song = playlist.getOrNull(currentIndex) ?: return position
    return copyPosition(restorePlaylist, position, song, sameSong, direction = -1) ?: position
}

private fun PlayerQueueSnapshot.copyPosition(
    restorePlaylist: List<SongItem>,
    from: Int,
    song: SongItem,
    sameSong: (SongItem, SongItem) -> Boolean,
    direction: Int
): Int? {
    val copies = restorePlaylist.indices.filter { sameSong(song, restorePlaylist[it]) }
    if (copies.size <= 1) return copies.firstOrNull()
    val earlier = playlist.subList(0, currentIndex.coerceAtLeast(0)).count { sameSong(song, it) }
    return copies[(copies.indexOf(from).coerceAtLeast(0) + direction * earlier).mod(copies.size)]
}
