package moe.ouom.neriplayer.core.player.service.car

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * 车机只看得到当前歌曲附近的一百首，编号按需计算，几千首的队列不必每次改动都整张重算
 *
 * 编号取 SHA-256 的前 63 位，同一队列里撞号的概率可以忽略
 */
internal class CarQueueEntry(val index: Int, val song: SongItem, internal val key: String, internal val occurrence: Int) {
    private val lazyId = lazy(LazyThreadSafetyMode.PUBLICATION) {
        val digest = MessageDigest.getInstance("SHA-256")
        ByteBuffer.wrap(digest.digest("$key\u0000$occurrence".toByteArray(Charsets.UTF_8))).long and Long.MAX_VALUE
    }
    val id: Long by lazyId
    val idInitialized: Boolean get() = lazyId.isInitialized()
}

private val queueIdentityCache = CarQueueIdentityCache()

internal class CarQueueIdentityCache {
    private var source: List<SongItem>? = null
    private var entries: List<CarQueueEntry> = emptyList()

    @Synchronized
    fun entries(songs: List<SongItem>): List<CarQueueEntry> {
        if (!holdsSameSongs(songs)) entries = buildCarQueueEntries(songs, entries)
        source = songs
        return entries
    }

    // 队列快照每次发布都会复制歌单，只认列表引用必然失配；逐个比较歌曲引用远比整表重算 SHA-256 便宜
    private fun holdsSameSongs(songs: List<SongItem>): Boolean {
        val previous = source ?: return false
        if (previous === songs) return true
        if (previous.size != songs.size) return false
        val cached = previous.iterator()
        return songs.all { it === cached.next() }
    }

    @Synchronized
    fun clear() {
        source = null
        entries = emptyList()
    }
}

internal fun carQueueEntries(songs: List<SongItem>): List<CarQueueEntry> = queueIdentityCache.entries(songs)

internal fun clearCarQueueIdentityCache() = queueIdentityCache.clear()

private fun buildCarQueueEntries(songs: List<SongItem>, previous: List<CarQueueEntry>): List<CarQueueEntry> {
    val occurrences = HashMap<String, Int>(songs.size * 2)
    return songs.mapIndexed { index, song ->
        val reusable = previous.getOrNull(index)?.takeIf { it.song === song }
        val key = reusable?.key ?: song.stableKey()
        val occurrence = occurrences.getOrDefault(key, 0)
        occurrences[key] = occurrence + 1
        reusable?.takeIf { it.occurrence == occurrence } ?: CarQueueEntry(index, song, key, occurrence)
    }
}

internal fun carQueueItemId(songs: List<SongItem>, selectedIndex: Int): Long =
    carQueueEntries(songs).getOrNull(selectedIndex)?.id ?: -1L

internal fun carQueueIndex(songs: List<SongItem>, queueItemId: Long, selectedIndex: Int = 0): Int? {
    val entries = carQueueEntries(songs)
    val window = carQueueWindow(entries, selectedIndex)
    window.firstOrNull { it.id == queueItemId }?.let { return it.index }
    // 车机可能还在展示重排前的窗口
    if (window === entries) return null
    return entries.firstOrNull { it.id == queueItemId }?.index
}

internal fun carQueueWindow(entries: List<CarQueueEntry>, selectedIndex: Int): List<CarQueueEntry> {
    val limit = CAR_MEDIA_SESSION_QUEUE_LIMIT
    if (entries.size <= limit) return entries
    val start = (selectedIndex - limit / 2).coerceIn(0, entries.size - limit)
    return entries.subList(start, start + limit)
}

private const val CAR_MEDIA_SESSION_QUEUE_LIMIT = 100
