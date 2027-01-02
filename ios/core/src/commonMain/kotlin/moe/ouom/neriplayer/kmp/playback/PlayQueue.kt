package moe.ouom.neriplayer.kmp.playback

import kotlin.math.abs
import kotlin.random.Random
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Song

@Serializable
enum class RepeatMode { OFF, ALL, ONE }

/**
 * 播放队列，不可变，每次操作返回新的一份。
 *
 * 同一首歌只出现一次。随机播放是把队列真正打乱，所以“下一首”始终就是列表里的下一行，
 * [naturalOrder] 记着打乱前的顺序，关掉随机时照它还原
 */
@Serializable
data class PlayQueue(
    val songs: List<Song> = emptyList(),
    val index: Int = -1,
    val repeat: RepeatMode = RepeatMode.OFF,
    val shuffled: Boolean = false,
    val naturalOrder: List<String> = emptyList(),
    /** 从哪张本地歌单开始放的，0 表示不是；只用来统计歌单的播放次数 */
    val playlistId: Long = 0,
    /** 从平台的哪张歌单、专辑或歌手页开始放的，队列里点一下能回去 */
    val source: CollectionRef? = null,
    /** 心动模式开着：当前歌后面会不断补上推荐 */
    val heartbeat: Boolean = false,
    /** 心动模式补进来的歌，关掉时撤走；用户自己又加了一遍的就算用户的 */
    val recommended: Set<String> = emptySet()
) {
    val current: Song? get() = songs.getOrNull(index)

    /** 还是同一批歌、同样的先后，最多换了放到哪一首，界面不用重新读整张列表 */
    fun hasSameSongs(other: PlayQueue): Boolean = songs === other.songs

    /** 除了放到哪一首，别的都没变 */
    internal fun differsOnlyInSpot(other: PlayQueue): Boolean =
        hasSameSongs(other) && copy(songs = emptyList(), index = 0) == other.copy(songs = emptyList(), index = 0)

    fun replace(items: List<Song>, startIndex: Int, playlistId: Long = 0, source: CollectionRef? = null, random: Random = Random): PlayQueue {
        val selected = items.getOrNull(startIndex)
        // 在同一张列表里点了另一首：歌还是那些，界面和存下来的都不用换
        val unique = items.distinctBy { it.key }.let { if (it == songs) songs else it }
        if (unique.isEmpty()) return copy(songs = emptyList(), index = -1, naturalOrder = emptyList(), source = null, heartbeat = false, recommended = emptySet())
        val start = unique.indexOfFirst { it.key == selected?.key }.coerceAtLeast(0)
        // 在同一张列表里点另一首，心动模式接着开；换了别的内容就关掉
        val isSameList = heartbeat && songs.filter { it.key !in recommended }.map { it.key } == unique.map { it.key }
        val plain = copy(
            songs = unique, index = start, naturalOrder = emptyList(), shuffled = false, playlistId = playlistId, source = source,
            heartbeat = isSameList && !shuffled, recommended = emptySet()
        )
        return if (shuffled) plain.shuffle(random) else plain
    }

    fun shuffle(random: Random = Random): PlayQueue {
        if (heartbeat) return stopHeartbeat().shuffle(random)
        if (songs.isEmpty()) return copy(shuffled = true)
        val playing = current ?: songs.first()
        val rest = songs.filter { it.key != playing.key }.shuffled(random)
        return copy(
            songs = listOf(playing) + rest,
            index = 0,
            shuffled = true,
            naturalOrder = if (shuffled) naturalOrder else songs.map { it.key }
        )
    }

    fun unshuffle(): PlayQueue {
        val playing = current
        val rank = naturalOrder.withIndex().associate { (position, key) -> key to position }
        // 打乱之后才加进来的歌没有原始位置，按现有先后接在末尾
        val restored = songs.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
        return copy(
            songs = restored,
            index = restored.indexOfFirst { it.key == playing?.key },
            shuffled = false,
            naturalOrder = emptyList()
        )
    }

    // region 接着放哪一首，要跳过的位置由调用的人给

    /** 自动续播的下一步，null 表示放完就停。单曲循环返回自己 */
    internal fun advance(skips: QueueSkips = NoSkips, random: Random = Random): PlayQueue? = when {
        songs.isEmpty() -> null
        repeat == RepeatMode.ONE -> this
        else -> ahead(skips)?.let { copy(index = it) } ?: if (repeat == RepeatMode.ALL) wrap(skips, random) else null
    }

    /** 手动下一首：到头总能回到开头 */
    internal fun skipForward(skips: QueueSkips = NoSkips, random: Random = Random): PlayQueue? =
        if (songs.isEmpty()) null else ahead(skips)?.let { copy(index = it) } ?: wrap(skips, random)

    internal fun skipBackward(skips: QueueSkips = NoSkips): PlayQueue? =
        if (songs.isEmpty()) null else copy(index = behind(skips) ?: last(skips))

    private fun ahead(skips: QueueSkips, from: Int = index): Int? = (from + 1..songs.lastIndex).firstOrNull { !skips(it) }

    private fun behind(skips: QueueSkips, from: Int = index): Int? = (from - 1 downTo 0).firstOrNull { !skips(it) }

    private fun first(skips: QueueSkips): Int = ahead(skips, from = -1) ?: 0

    private fun last(skips: QueueSkips): Int = behind(skips, from = songs.size) ?: songs.lastIndex

    /** 新一轮随机重新洗牌，并避开刚放完的那首 */
    private fun wrap(skips: QueueSkips, random: Random): PlayQueue {
        if (!shuffled || songs.size < 3) return copy(index = first(skips))
        val order = songs.indices.shuffled(random).toMutableList()
        if (order.firstOrNull { !skips(it) } == index) {
            order.remove(index)
            order.add(index)
        }
        return copy(songs = order.map(songs::get), index = order.indexOfFirst { !skips(it) }.coerceAtLeast(0))
    }

    /** 可以提前准备的下一首；下一步会重新洗牌或重复自己时没有意义 */
    internal fun upcoming(skips: QueueSkips = NoSkips): Song? {
        if (repeat == RepeatMode.ONE) return null
        val next = ahead(skips) ?: first(skips).takeIf { repeat == RepeatMode.ALL && !shuffled && it != index }
        return next?.let(songs::getOrNull)
    }

    /** 往后或者往前数第 [distance] 首在哪，正数往后。到头以后接着从另一头数；下一轮要重新洗牌时还不知道是哪一首 */
    internal fun indexBeside(distance: Int, skips: QueueSkips = NoSkips): Int? {
        if (distance == 0 || index < 0 || songs.size < 2) return null
        var at = index
        repeat(abs(distance)) {
            val next = if (distance > 0) ahead(skips, at) ?: first(skips).takeUnless { shuffled } else behind(skips, at) ?: last(skips)
            // 别的都要跳过，绕一圈又是它自己，等于那边没有歌
            at = next?.takeIf { it != at } ?: return null
        }
        return at
    }

    /** 从 [before] 往后换到了这里，中间越过了哪些。绕回开头时可能重新洗过牌，两边的顺序不一样 */
    internal fun passedSince(before: PlayQueue): List<Song> =
        if (songs === before.songs && index > before.index) songs.subList(before.index + 1, index)
        else before.songs.drop(before.index + 1) + songs.take(index)

    /** 后面紧跟着的、要跳过的那几首 */
    internal fun skippedAhead(skips: QueueSkips): List<Song> = (index + 1..songs.lastIndex).takeWhile(skips).map(songs::get)

    /** 正在放的那首删掉以后接着放哪首：从 [index] 往后找，后面没有再往前找 */
    internal fun settled(skips: QueueSkips): PlayQueue = copy(index = ahead(skips, index - 1) ?: behind(skips) ?: index)

    // endregion

    fun jumpTo(target: Int): PlayQueue? = if (target in songs.indices) copy(index = target) else null

    fun insertNext(items: List<Song>): PlayQueue {
        val playing = current
        val added = items.distinctBy { it.key }.filter { it.key != playing?.key }
        val keys = added.mapTo(HashSet()) { it.key }
        val remaining = songs.filter { it.key !in keys }
        val position = remaining.indexOfFirst { it.key == playing?.key } + 1
        val merged = remaining.take(position) + added + remaining.drop(position)
        return copy(
            songs = merged, index = if (playing == null) merged.indices.firstOrNull() ?: -1 else position - 1,
            recommended = recommended - items.mapTo(HashSet()) { it.key }
        )
    }

    fun append(items: List<Song>): PlayQueue {
        val existing = songs.mapTo(HashSet()) { it.key }
        val merged = songs + items.filter { existing.add(it.key) }
        return copy(
            songs = merged, index = if (index < 0 && merged.isNotEmpty()) 0 else index,
            recommended = recommended - items.mapTo(HashSet()) { it.key }
        )
    }

    /** 用户要放到最后的。已经在队列里的挪过去；正在放的留在原处，不然中间还没放的会被整段跳过 */
    fun enqueue(items: List<Song>): PlayQueue {
        val moved = items.mapTo(HashSet()) { it.key } - current?.key
        val kept = songs.filter { it.key !in moved }
        return copy(songs = kept, index = kept.indexOfFirst { it.key == current?.key }).append(items)
    }

    /** 打乱之前是不是正好这个顺序 */
    fun isInOrder(keys: List<String>): Boolean = keys == if (shuffled) naturalOrder else songs.map { it.key }

    /** 换成另一批歌，正在放的留着，[wanted] 里没有它就放回最前面。随机播放开着时照新的一批重新洗 */
    fun rearranged(wanted: List<Song>, random: Random = Random): PlayQueue {
        val playing = current ?: return this
        val known = songs.associateBy { it.key }
        val unique = wanted.distinctBy { it.key }.map { known[it.key] ?: it }
        val next = if (unique.any { it.key == playing.key }) unique else listOf(playing) + unique
        val plain = copy(songs = next, index = next.indexOfFirst { it.key == playing.key }, shuffled = false, naturalOrder = emptyList(), recommended = emptySet())
        return if (shuffled) plain.shuffle(random) else plain
    }

    // region 心动模式

    /** 心动模式和随机播放只能开一个 */
    fun startHeartbeat(): PlayQueue = (if (shuffled) unshuffle() else this).copy(heartbeat = true)

    /** 撤走还没轮到的推荐，正在放的那首留着 */
    fun stopHeartbeat(): PlayQueue {
        if (!heartbeat && recommended.isEmpty()) return this
        val playing = current
        val left = songs.filter { it.key !in recommended || it.key == playing?.key }
        return copy(songs = left, index = left.indexOfFirst { it.key == playing?.key }, heartbeat = false, recommended = emptySet())
    }

    /** 当前歌后面紧跟着的推荐还剩几首 */
    val recommendedAhead: Int get() = songs.drop(index + 1).takeWhile { it.key in recommended }.size

    /** 新的一批接在还没放的推荐后面，原来的队列往后让 */
    fun addRecommendations(items: List<Song>): PlayQueue {
        val existing = songs.mapTo(HashSet()) { it.key }
        val added = items.filter { existing.add(it.key) }
        val position = index + 1 + recommendedAhead
        return copy(songs = songs.take(position) + added + songs.drop(position), recommended = recommended + added.map { it.key })
    }

    // endregion

    /** 删掉正在播放的歌时，[index] 落在接替它的那一首上 */
    fun remove(key: String): PlayQueue {
        val position = songs.indexOfFirst { it.key == key }
        if (position < 0) return this
        val left = songs.filterIndexed { i, _ -> i != position }
        val next = when {
            left.isEmpty() -> -1
            position < index -> index - 1
            else -> index.coerceAtMost(left.lastIndex)
        }
        return copy(songs = left, index = next, naturalOrder = naturalOrder - key, recommended = recommended - key)
    }

    /** 一次删掉几首；正在放的也在里面时，接替它的是后面第一首留下来的 */
    fun removeAll(keys: Set<String>): PlayQueue {
        val left = songs.filter { it.key !in keys }
        if (left.size == songs.size) return this
        val next = current?.let { playing ->
            if (playing.key !in keys) left.indexOfFirst { it.key == playing.key }
            else songs.take(index).count { it.key !in keys }.coerceAtMost(left.lastIndex)
        } ?: -1
        return copy(songs = left, index = if (left.isEmpty()) -1 else next, naturalOrder = naturalOrder - keys, recommended = recommended - keys)
    }

    fun move(from: Int, to: Int): PlayQueue {
        if (from !in songs.indices || to !in songs.indices || from == to) return this
        val playing = current
        val list = songs.toMutableList()
        list.add(to, list.removeAt(from))
        return copy(songs = list, index = list.indexOfFirst { it.key == playing?.key })
    }

    /** 只换显示的样子，还是原来那些歌。没有变化时返回自己 */
    fun relabeled(change: (Song) -> Song): PlayQueue {
        val changed = songs.map(change)
        return if (changed.indices.all { changed[it] === songs[it] }) this else copy(songs = changed)
    }

    /** 歌名或封面改了的换成新的，没有变化时返回自己 */
    fun withDetails(changed: Map<String, Song>): PlayQueue =
        if (songs.none { old -> changed[old.key]?.let { it != old } == true }) this else copy(songs = songs.map { changed[it.key] ?: it })

    /**
     * 从局域网房间里出来，房间只记得有哪些歌。大半还是进去之前的那些，就把原来的顺序和从哪张歌单来的接回来；
     * 在房间里换过一批歌的，和 [before] 就没有关系了
     */
    fun continuing(before: PlayQueue): PlayQueue {
        val known = before.songs.mapTo(HashSet()) { it.key }
        if (songs.count { it.key in known } * 2 <= songs.size) return this
        val order = if (before.shuffled) before.naturalOrder else before.songs.map { it.key }
        val left = songs.mapTo(HashSet()) { it.key }
        return copy(naturalOrder = if (shuffled) order.filter { it in left } else emptyList(), playlistId = before.playlistId, source = before.source)
    }

    /** 听过的留着，只去掉还没轮到的 */
    fun dropUpcoming(): PlayQueue {
        val kept = songs.take(index + 1)
        val keys = kept.mapTo(HashSet()) { it.key }
        return copy(songs = kept, naturalOrder = naturalOrder.filter { it in keys }, recommended = recommended.intersect(keys))
    }

    /** 撤销 [dropUpcoming]：去掉的接回后面，打乱之前排在哪、哪些是推荐的也还回来 */
    fun putBack(before: PlayQueue): PlayQueue {
        val here = songs.mapTo(HashSet()) { it.key }
        val stayed = before.songs.take(before.index + 1).mapTo(HashSet()) { it.key }
        // 清空以后漫游又补了歌的话，去掉的还排在它们前面
        val place = maxOf(songs.indexOfLast { it.key in stayed }, index) + 1
        val gone = before.songs.drop(before.index + 1).filter { it.key !in here }
        val whole = append(gone).copy(songs = songs.take(place) + gone + songs.drop(place))
        val keys = here + gone.map { it.key }
        // 清空以后重新排过，或者换了一批歌的，打乱之前的顺序以现在的为准，接回来的排在末尾
        val ordered = naturalOrder.toHashSet()
        val isSameOrder = shuffled && before.shuffled && naturalOrder == before.naturalOrder.filter { it in ordered }
        return whole.copy(
            naturalOrder = if (isSameOrder) before.naturalOrder.filter { it in keys } else whole.naturalOrder,
            // 清空以后又自己加回来的那几首，已经不算推荐的了
            recommended = if (heartbeat) whole.recommended + gone.map { it.key }.filter { it in before.recommended } else whole.recommended
        )
    }

    fun keepOnlyCurrent(): PlayQueue {
        val playing = current ?: return copy(songs = emptyList(), index = -1, naturalOrder = emptyList(), recommended = emptySet())
        return copy(
            songs = listOf(playing), index = 0, naturalOrder = if (shuffled) listOf(playing.key) else emptyList(),
            recommended = recommended.intersect(setOf(playing.key))
        )
    }
}
