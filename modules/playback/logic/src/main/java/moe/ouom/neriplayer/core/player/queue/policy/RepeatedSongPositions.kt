package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot

/** 同一首歌的几份现在排第几、原来排第几；[guessed] 表示有几份改过内容，分不清谁是谁 */
internal class CopyPairs(val places: Map<Int, Int>, val guessed: Boolean)

/**
 * 同一首歌排了几次时，找出现在的每一份 [copies] 原来在 [places] 的哪里
 *
 * 先认原来的那个对象，再认内容相同的。剩下分不清的按先后对应：队列里的第一份对应开始随机时在播的
 * [start]，后面几份依次往下数，数完再从头接着数。只看现在的位置，不看怎么换过来的，来回换歌结果都一样
 */
internal fun pairCopies(copies: List<IndexedValue<SongItem>>, places: List<IndexedValue<SongItem>>, start: Int): CopyPairs {
    if (copies.size == 1 && places.size == 1) return CopyPairs(mapOf(copies[0].index to places[0].index), guessed = false)
    val remaining = copies.toMutableList()
    val first = places.indexOfFirst { it.index == start }.coerceAtLeast(0)
    val unmatched = (places.drop(first) + places.take(first)).toMutableList()
    val found = HashMap<Int, Int>()

    fun match(same: (SongItem, SongItem) -> Boolean) = unmatched.removeAll { place ->
        val at = remaining.indexOfFirst { same(it.value, place.value) }
        if (at >= 0) found[remaining.removeAt(at).index] = place.index
        at >= 0
    }

    match { copy, place -> copy === place }
    match { copy, place -> copy == place }
    remaining.zip(unmatched) { copy, place -> found[copy.index] = place.index }
    return CopyPairs(found, guessed = remaining.any { it.value != remaining.first().value })
}

/** 在播的 [song] 排在第几。同一首歌排了几次时以播放位置 [row] 上的那份为准，那里不是它才取第一份；没有这首歌时是 -1 */
fun List<SongItem>.playingRow(song: SongItem, row: Int, sameSong: (SongItem, SongItem) -> Boolean): Int =
    if (getOrNull(row)?.let { sameSong(it, song) } == true) row else indexOfFirst { sameSong(it, song) }

/** 在播的 [song] 在随机播放前的 [restorePlaylist] 里排第几，没有这首歌时是 null */
fun PlayerQueueSnapshot.positionBeforeShuffle(
    restorePlaylist: List<SongItem>,
    start: Int,
    song: SongItem?,
    sameSong: (SongItem, SongItem) -> Boolean
): Int? = song?.let { copiesOf(it, restorePlaylist, sameSong) }?.let { positionBeforeShuffle(it, start) }

/** [positionBeforeShuffle] 反过来算：知道在播的这一份原来在 [position]，求开始随机时在播的是哪一份 */
fun PlayerQueueSnapshot.positionAtShuffleStart(
    restorePlaylist: List<SongItem>,
    position: Int,
    sameSong: (SongItem, SongItem) -> Boolean
): Int {
    val copies = playlist.getOrNull(currentIndex)?.let { copiesOf(it, restorePlaylist, sameSong) } ?: return position
    return copies.before.firstOrNull { positionBeforeShuffle(copies, it.index) == position }?.index ?: position
}

private class SongCopies(val now: List<IndexedValue<SongItem>>, val before: List<IndexedValue<SongItem>>)

private fun PlayerQueueSnapshot.copiesOf(
    song: SongItem,
    restorePlaylist: List<SongItem>,
    sameSong: (SongItem, SongItem) -> Boolean
): SongCopies {
    val before = restorePlaylist.withIndex().filter { sameSong(song, it.value) }
    // 只排了一次的歌不用再翻一遍现在的队列
    return SongCopies(if (before.size > 1) playlist.withIndex().filter { sameSong(song, it.value) } else emptyList(), before)
}

private fun PlayerQueueSnapshot.positionBeforeShuffle(copies: SongCopies, start: Int): Int? =
    pairCopies(copies.now, copies.before, start).places[currentIndex] ?: copies.before.firstOrNull()?.index
