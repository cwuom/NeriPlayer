package moe.ouom.neriplayer.data.local.database.store

import moe.ouom.neriplayer.data.local.database.dao.LocalPlaylistDao
import moe.ouom.neriplayer.data.local.database.dao.PlaylistMemberPosition
import moe.ouom.neriplayer.data.local.database.entity.PlaylistMemberEntity

/**
 * 写入歌单成员，位置按库里现有的来定
 *
 * 位置只用来排先后，可以是负数，中间也可以空着。每次都从 0 连着数的话，收藏一首歌插到最前面，
 * 后面几千行都要跟着改
 */
internal class LocalPlaylistMemberWriter(private val dao: LocalPlaylistDao) {
    private val placed = HashMap<Long, Map<String, Int>>()
    private val moved = LinkedHashMap<Long, MutableMap<String, Int>>()

    /** [orders] 是成员或先后变了的歌单，按新的先后列出全部歌曲 */
    suspend fun write(orders: Map<Long, List<String>>, members: Sequence<List<PlaylistMemberEntity>>) {
        orders.forEach { (playlistId, order) -> place(playlistId, order) }
        members.forEach { rows -> dao.insertMembers(inPlace(rows)) }
        moved.forEach { (playlistId, positions) ->
            positions.forEach { (identityKey, position) -> dao.updateMemberPosition(playlistId, identityKey, position) }
        }
    }

    private suspend fun place(playlistId: Long, order: List<String>) {
        val stored = dao.getMemberPositions(playlistId).byIdentity()
        val positions = placePlaylistMembers(stored, order)
        placed[playlistId] = positions
        moved[playlistId] = positions.filterTo(LinkedHashMap<String, Int>()) { (key, position) -> (stored[key] ?: position) != position }
    }

    private suspend fun inPlace(rows: List<PlaylistMemberEntity>): List<PlaylistMemberEntity> {
        // 只改了歌曲信息的歌单没有重排，这几行留在原来的位置
        val kept = rows.filter { it.playlistId !in placed }.groupBy({ it.playlistId }, { it.identityKey })
            .mapValues { (playlistId, keys) -> dao.getMemberPositionsByIdentityKeys(playlistId, keys).byIdentity() }
        return rows.map { row ->
            moved[row.playlistId]?.remove(row.identityKey)
            val position = (placed[row.playlistId] ?: kept.getValue(row.playlistId))[row.identityKey]
            if (position == null) row else row.copy(displayPosition = position, orderTieBreak = position)
        }
    }

    private fun List<PlaylistMemberPosition>.byIdentity(): Map<String, Int> = associate { it.identityKey to it.displayPosition }
}

/**
 * 按 [order] 给每首歌定位置
 *
 * [stored] 里先后没变的留在原处，新歌放进空着的地方；放不下或先后变了才重新连着排
 */
internal fun placePlaylistMembers(stored: Map<String, Int>, order: List<String>): Map<String, Int> {
    val kept = order.mapNotNull(stored::get)
    val inOrder = kept.zipWithNext().all { (before, after) -> before < after }
    val placed = if (inOrder) placeNewMembers(stored, order) else null
    return placed ?: renumberMembers(kept.minOrNull() ?: 0, order)
}

private fun renumberMembers(first: Int, order: List<String>): Map<String, Int> =
    order.withIndex().associate { (index, key) -> key to first + index }

private fun placeNewMembers(stored: Map<String, Int>, order: List<String>): Map<String, Int>? {
    val positions = LinkedHashMap<String, Int>(order.size)
    val waiting = ArrayList<String>()
    var before: Int? = null
    order.forEach { key ->
        val position = stored[key]
        if (position == null) {
            waiting += key
        } else {
            val start = startOfNewMembers(waiting.size, before, position, stored) ?: return null
            waiting.forEachIndexed { index, new -> positions[new] = start + index }
            waiting.clear()
            positions[key] = position
            before = position
        }
    }
    // 读不懂的歌还留在库里，接在它们后面，不和它们抢位置
    val last = stored.values.maxOrNull() ?: -1
    waiting.forEachIndexed { index, new -> positions[new] = last + 1 + index }
    return positions
}

/** 这一串新歌从哪里排起；夹在两首歌中间又放不下时返回空 */
private fun startOfNewMembers(count: Int, before: Int?, after: Int, stored: Map<String, Int>): Int? = when {
    count == 0 -> after
    before == null -> stored.values.min() - count
    after - before > count -> before + 1
    else -> null
}
