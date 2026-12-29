package moe.ouom.neriplayer.data.playlist.history

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 对比一次提交前后的歌单列表，只产出歌单级的结构变化
 *
 * 歌曲元数据、封面、歌单排列顺序这类变化不进入记录：它们不是用户要找回的"操作"，
 * 记下来只会淹没真正的增删改
 */
internal fun diffLocalPlaylists(
    before: List<LocalPlaylist>,
    after: List<LocalPlaylist>,
    displayName: (LocalPlaylist) -> String = { it.name }
): List<LocalPlaylistHistoryChange> {
    val beforeById = before.withIndex().associateBy { it.value.id }
    val afterById = after.associateBy { it.id }
    val changes = ArrayList<LocalPlaylistHistoryChange>()
    after.forEach { next ->
        val previous = beforeById[next.id]?.value
        if (previous === next) return@forEach
        val change = if (previous == null) {
            LocalPlaylistHistoryChange(
                playlistId = next.id,
                nameBefore = null,
                nameAfter = displayName(next),
                created = true,
                added = next.songs.mapIndexed { index, song -> song.historyRef(index) }
            )
        } else {
            diffPlaylistSongs(previous, next, displayName)
        }
        if (change != null) changes += change
    }
    before.forEachIndexed { index, previous ->
        if (previous.id in afterById) return@forEachIndexed
        changes += LocalPlaylistHistoryChange(
            playlistId = previous.id,
            nameBefore = displayName(previous),
            nameAfter = null,
            deleted = true,
            deletedIndex = index,
            deletedPlaylist = previous.copy(songs = previous.songs.mapTo(ArrayList()) { it.compactForHistory() })
        )
    }
    return changes
}

private fun diffPlaylistSongs(
    previous: LocalPlaylist,
    next: LocalPlaylist,
    displayName: (LocalPlaylist) -> String
): LocalPlaylistHistoryChange? {
    val nameBefore = displayName(previous)
    val nameAfter = displayName(next)
    if (previous.songs === next.songs || sameSongInstances(previous.songs, next.songs)) {
        // 歌曲列表是同一个对象，只可能改了名或元信息，不必计算身份键
        return if (nameBefore == nameAfter) null
        else LocalPlaylistHistoryChange(playlistId = next.id, nameBefore = nameBefore, nameAfter = nameAfter)
    }
    val beforeKeys = previous.songs.map { it.stableKey() }
    val afterKeys = next.songs.map { it.stableKey() }
    if (nameBefore == nameAfter && beforeKeys == afterKeys) return null

    val beforeSet = beforeKeys.toHashSet()
    val afterSet = afterKeys.toHashSet()
    val removed = previous.songs.withIndex().mapNotNull { (index, song) ->
        val key = beforeKeys[index]
        if (key in afterSet) null else LocalPlaylistHistoryRemovedSong(song.compactForHistory(), key, index)
    }
    val added = next.songs.withIndex().mapNotNull { (index, song) ->
        val key = afterKeys[index]
        if (key in beforeSet) null else song.historyRef(index, key)
    }
    val retainedBefore = beforeKeys.filter { it in afterSet }
    val retainedAfter = afterKeys.filter { it in beforeSet }
    val moves = if (retainedBefore == retainedAfter) emptyList() else computeHistoryMoves(retainedBefore, retainedAfter)
    if (nameBefore == nameAfter && removed.isEmpty() && added.isEmpty() && moves.isEmpty()) return null
    return LocalPlaylistHistoryChange(
        playlistId = next.id,
        nameBefore = nameBefore,
        nameAfter = nameAfter,
        added = added,
        removed = removed,
        moves = moves,
        movedCount = moves.size
    )
}

/** 规范化会复制列表但复用歌曲对象，逐个比引用能跳过绝大多数未改动的歌单 */
private fun sameSongInstances(before: List<SongItem>, after: List<SongItem>): Boolean =
    before.size == after.size && before.indices.all { before[it] === after[it] }

/**
 * 用最长递增子序列找出"没动过"的歌，其余视为被移动
 *
 * 返回的移动按原顺序排列，回放时依次插到原前驱之后即可还原
 */
internal fun computeHistoryMoves(before: List<String>, after: List<String>): List<LocalPlaylistHistoryMove> {
    if (before.size < 2) return emptyList()
    val positionInAfter = HashMap<String, Int>(after.size * 2)
    after.forEachIndexed { index, key -> positionInAfter.putIfAbsent(key, index) }
    val sequence = IntArray(before.size) { positionInAfter[before[it]] ?: -1 }
    val stable = longestIncreasingSubsequenceMask(sequence)
    return before.indices.filterNot { stable[it] }.map { index ->
        LocalPlaylistHistoryMove(
            key = before[index],
            previousKey = before.getOrNull(index - 1),
            beforeIndex = index
        )
    }
}

/**
 * 在当前顺序上回放移动记录
 *
 * 当前顺序和记录时一致时得到原顺序；期间又有增删时，缺失的歌跳过，
 * 前驱不在了就按原位置就近放回
 */
internal fun applyHistoryMoves(current: List<String>, moves: List<LocalPlaylistHistoryMove>): List<String> {
    if (moves.isEmpty()) return current
    val currentSet = current.toHashSet()
    val movedKeys = moves.mapTo(HashSet()) { it.key }
    // 按前驱插入用键索引的链表，整张歌单倒序回放也是线性的；逐首 indexOf 在几万首时会卡上数秒
    val result = KeyedLinkedList(current.size)
    current.forEach { if (it !in movedKeys) result.append(it) }
    moves.forEach { move ->
        if (move.key !in currentSet || move.key in result) return@forEach
        val anchor = move.previousKey
        when {
            anchor == null -> result.insertAfter(null, move.key)
            anchor in result -> result.insertAfter(anchor, move.key)
            else -> result.insertAt(move.beforeIndex.coerceIn(0, result.size), move.key)
        }
    }
    return result.toList()
}

/** 只支持不重复的键；歌单里的身份键本来就唯一，重复的会被忽略 */
private class KeyedLinkedList(capacity: Int) {
    // null 作为表头哨兵
    private val next = HashMap<String?, String?>(capacity * 2)
    private var tail: String? = null
    var size = 0
        private set

    operator fun contains(key: String): Boolean = next.containsKey(key)

    fun append(key: String) {
        if (key !in this) insertAfter(tail, key)
    }

    fun insertAfter(anchor: String?, key: String) {
        val following = next[anchor]
        next[anchor] = key
        next[key] = following
        if (following == null) tail = key
        size++
    }

    /** 前驱已不在时的兜底，只在期间有增删时走到 */
    fun insertAt(index: Int, key: String) {
        var anchor: String? = null
        repeat(index) { anchor = next[anchor] }
        insertAfter(anchor, key)
    }

    fun toList(): List<String> {
        val list = ArrayList<String>(size)
        var key = next[null]
        while (key != null) {
            list += key
            key = next[key]
        }
        return list
    }
}

private fun longestIncreasingSubsequenceMask(sequence: IntArray): BooleanArray {
    val tails = IntArray(sequence.size)
    val previous = IntArray(sequence.size) { -1 }
    var length = 0
    sequence.forEachIndexed { index, value ->
        if (value < 0) return@forEachIndexed
        var low = 0
        var high = length
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sequence[tails[mid]] < value) low = mid + 1 else high = mid
        }
        if (low > 0) previous[index] = tails[low - 1]
        tails[low] = index
        if (low == length) length++
    }
    val mask = BooleanArray(sequence.size)
    var cursor = if (length > 0) tails[length - 1] else -1
    while (cursor >= 0) {
        mask[cursor] = true
        cursor = previous[cursor]
    }
    return mask
}

private fun SongItem.historyRef(index: Int, key: String = stableKey()) = LocalPlaylistHistorySongRef(
    key = key,
    name = customName ?: name,
    artist = customArtist ?: artist,
    index = index,
    tokens = syncMembershipTokens?.takeIf { it.isNotEmpty() }
)

/**
 * 在线歌词缓存可以重新获取，删除记录里不保存，避免记录体积膨胀
 *
 * 旧数据无法区分用户修改和网络缓存（null），这类歌曲保守地完整保留
 */
internal fun SongItem.compactForHistory(): SongItem {
    if (lyricSyncEdited != false) return this
    return copy(
        matchedLyric = null,
        matchedTranslatedLyric = null,
        matchedRomanizedLyric = null,
        originalLyric = null,
        originalTranslatedLyric = null,
        originalRomanizedLyric = null
    )
}
