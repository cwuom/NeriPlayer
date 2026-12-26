package moe.ouom.neriplayer.data.sync.merge.playlist

import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost

/**
 * 歌单之间的先后没有单独的时间记录，只能从歌单的修改时间推断。
 *
 * 结果不能取决于谁是本机、谁是远端，否则几台设备或两个同步目标会各自坚持一种顺序，轮流上传，永远停不下来
 */
internal class SyncPlaylistOrder(private val host: SyncMergeHost) {
    fun order(
        local: List<SyncPlaylist>,
        remote: List<SyncPlaylist>,
        mergedById: Map<Long, SyncPlaylist>
    ): List<SyncPlaylist> {
        val localActive = local.filter { mergedById[it.id]?.isDeleted == false }
        val remoteActive = remote.filter { mergedById[it.id]?.isDeleted == false }
        val sources = if (localLeads(movable(localActive), movable(remoteActive))) {
            localActive + remoteActive
        } else {
            remoteActive + localActive
        }
        val orderedIds = sources.mapTo(LinkedHashSet(), SyncPlaylist::id)
        // 已删歌单没有显示顺序，统一排在最后并按编号的文字排序，和桌面端一致
        mergedById.keys.sortedBy(Long::toString).forEach(orderedIds::add)
        return orderedIds.mapNotNull(mergedById::get)
    }

    private fun localLeads(local: List<SyncPlaylist>, remote: List<SyncPlaylist>): Boolean {
        val shared = local.map(SyncPlaylist::id).toSet() intersect remote.map(SyncPlaylist::id).toSet()
        val localShared = local.filter { it.id in shared }
        val remoteShared = remote.filter { it.id in shared }
        val (localFirst, remoteFirst) = localShared.zip(remoteShared).firstOrNull { (left, right) -> left.id != right.id }
            // 共有的歌单先后一致时，跟着歌单更多的一边，新歌单才会留在创建时的位置
            ?: return local.size > shared.size
        // 拖动会把所有歌单的修改时间一起更新，单独改一个歌单只动它自己，所以最早的那个时间不会早于最后一次拖动
        val localMovedAt = localShared.minOf(SyncPlaylist::modifiedAt)
        val remoteMovedAt = remoteShared.minOf(SyncPlaylist::modifiedAt)
        if (localMovedAt != remoteMovedAt) return localMovedAt > remoteMovedAt
        return localFirst.id.toString() < remoteFirst.id.toString()
    }

    // 系统歌单的位置由各端自己固定，不是用户拖出来的
    private fun movable(playlists: List<SyncPlaylist>): List<SyncPlaylist> =
        playlists.filter { host.systemPlaylist(it.id, it.name) == null }
}
