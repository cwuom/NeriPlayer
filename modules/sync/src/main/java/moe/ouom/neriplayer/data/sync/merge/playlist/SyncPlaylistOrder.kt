package moe.ouom.neriplayer.data.sync.merge.playlist

import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost

/**
 * 歌单之间的先后没有单独的时间记录，只能从歌单的修改时间推断。
 *
 * 分不出先后时不能坚持本机的顺序，否则几台设备会各自改回自己的样子，轮流上传，永远停不下来
 */
internal class SyncPlaylistOrder(private val host: SyncMergeHost, private val baseline: SyncPlaylistBaseline) {
    fun order(
        local: List<SyncPlaylist>,
        remote: List<SyncPlaylist>,
        mergedById: Map<Long, SyncPlaylist>
    ): List<SyncPlaylist> {
        val localActive = active(local, mergedById)
        val remoteActive = active(remote, mergedById)
        val sources = if (localLeads(movable(localActive), movable(remoteActive))) {
            localActive + remoteActive
        } else {
            remoteActive + localActive
        }
        val orderedIds = LinkedHashSet(ids(sources))
        // 已删歌单统一排在最后并按编号的文字排序，和桌面端一致
        mergedById.keys.sortedBy(Long::toString).forEach(orderedIds::add)
        return orderedIds.mapNotNull(mergedById::get)
    }

    private fun localLeads(local: List<SyncPlaylist>, remote: List<SyncPlaylist>): Boolean {
        val shared = ids(local).toSet() intersect ids(remote).toSet()
        // 完全没有共有歌单时是第一次合到一起，本机的排在前面
        if (shared.isEmpty()) return true
        val localShared = only(shared, local)
        val remoteShared = only(shared, remote)
        val localIds = ids(localShared)
        val remoteIds = ids(remoteShared)
        val localHasMore = local.size > shared.size
        // 先后一致、只有一边多出歌单时跟着多的一边，新歌单才会留在创建时的位置
        if (localIds == remoteIds && localHasMore != remote.size > shared.size) return localHasMore
        val movedLater = movedAt(localShared).compareTo(movedAt(remoteShared))
        return if (movedLater == 0) settledAsLocal(localIds, remoteIds) else movedLater > 0
    }

    // 拖动会把所有歌单的修改时间一起更新，单独改一个歌单只动它自己，所以最早的那个时间不会早于最后一次拖动
    private fun movedAt(playlists: List<SyncPlaylist>): Long = playlists.minOf(SyncPlaylist::modifiedAt)

    // 同时开着两个同步目标时，本机顺序可能刚被另一个目标改过。两个目标要靠固定的规则选出同一份，
    // 只往一个方向改，才不会来回换；没有这种情况就跟随远端，也不会和旧版本互相纠正
    private fun settledAsLocal(localIds: List<Long>, remoteIds: List<Long>): Boolean =
        movedByAnotherTarget(localIds) && comesFirst(localIds, remoteIds)

    private fun movedByAnotherTarget(localIds: List<Long>): Boolean {
        val previous = baseline.playlistOrder ?: return false
        return previous.filter(localIds::contains) != localIds.filter(previous::contains)
    }

    private fun comesFirst(left: List<Long>, right: List<Long>): Boolean {
        val (first, second) = left.zip(right).firstOrNull { (a, b) -> a != b } ?: return false
        return first.toString() < second.toString()
    }

    private fun ids(playlists: List<SyncPlaylist>): List<Long> = playlists.map(SyncPlaylist::id)

    private fun only(ids: Set<Long>, playlists: List<SyncPlaylist>): List<SyncPlaylist> = playlists.filter { it.id in ids }

    // 删除记录没有显示位置，歌单被另一端留下时，位置只能来自还留着它的那一端
    private fun active(playlists: List<SyncPlaylist>, mergedById: Map<Long, SyncPlaylist>): List<SyncPlaylist> =
        playlists.filter { !it.isDeleted && mergedById[it.id]?.isDeleted == false }

    // 系统歌单的位置由各端自己固定，不是用户拖出来的
    private fun movable(playlists: List<SyncPlaylist>): List<SyncPlaylist> =
        playlists.filter { host.systemPlaylist(it.id, it.name) == null }
}
