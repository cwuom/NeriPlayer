package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot

/** 同一首歌的几份现在排第几、原来排第几；[guessed] 表示有几份改过内容，分不清谁是谁 */
internal class CopyPairs(val places: Map<Int, Int>, val guessed: Boolean)

/**
 * 同一首歌排了几次时，找出现在的每一份 [copies] 原来在 [places] 的哪里
 *
 * 先认原来的那个对象，再认内容相同的，再认来源相同又只有一份的，在线版和下载版都改过也分得清。
 * 剩下分不清的按先后对应：队列里的第一份对应开始随机时在播的
 * [start]，后面几份依次往下数，数完再从头接着数。只看现在的位置，不看怎么换过来的，来回换歌结果都一样
 */
internal fun pairCopies(
    copies: List<IndexedValue<SongItem>>,
    places: List<IndexedValue<SongItem>>,
    start: Int,
    identity: QueueSongIdentity
): CopyPairs {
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
    fun List<IndexedValue<SongItem>>.hasOne(source: SongItem) = count { identity.samePlaybackSource(it.value, source) } == 1
    unmatched.filter { remaining.hasOne(it.value) && unmatched.hasOne(it.value) }.forEach { place ->
        val copy = remaining.firstOrNull { identity.samePlaybackSource(it.value, place.value) } ?: return@forEach
        found[copy.index] = place.index
        remaining.remove(copy)
        unmatched.remove(place)
    }
    remaining.zip(unmatched) { copy, place -> found[copy.index] = place.index }
    return CopyPairs(found, guessed = remaining.any { it.value != remaining.first().value })
}

/** 在播的 [song] 在随机播放前的 [restorePlaylist] 里排第几，没有这首歌时是 null */
fun PlayerQueueSnapshot.positionBeforeShuffle(
    restorePlaylist: List<SongItem>,
    start: Int,
    song: SongItem?,
    identity: QueueSongIdentity
): Int? = song?.let { copiesOf(it, restorePlaylist, identity) }?.let { positionBeforeShuffle(it, start, identity) }

/** [positionBeforeShuffle] 反过来算：知道在播的这一份原来在 [position]，求开始随机时在播的是哪一份 */
fun PlayerQueueSnapshot.positionAtShuffleStart(
    restorePlaylist: List<SongItem>,
    position: Int,
    identity: QueueSongIdentity
): Int {
    val copies = playlist.getOrNull(currentIndex)?.let { copiesOf(it, restorePlaylist, identity) } ?: return position
    return copies.before.firstOrNull { positionBeforeShuffle(copies, it.index, identity) == position }?.index ?: position
}

private class SongCopies(val now: List<IndexedValue<SongItem>>, val before: List<IndexedValue<SongItem>>)

private fun PlayerQueueSnapshot.copiesOf(
    song: SongItem,
    restorePlaylist: List<SongItem>,
    identity: QueueSongIdentity
): SongCopies {
    val before = restorePlaylist.withIndex().filter { identity.sameIdentity(song, it.value) }
    // 只排了一次的歌不用再翻一遍现在的队列
    return SongCopies(if (before.size > 1) playlist.withIndex().filter { identity.sameIdentity(song, it.value) } else emptyList(), before)
}

private fun PlayerQueueSnapshot.positionBeforeShuffle(copies: SongCopies, start: Int, identity: QueueSongIdentity): Int? =
    pairCopies(copies.now, copies.before, start, identity).places[currentIndex] ?: copies.before.firstOrNull()?.index
