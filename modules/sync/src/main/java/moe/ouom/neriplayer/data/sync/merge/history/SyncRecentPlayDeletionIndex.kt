package moe.ouom.neriplayer.data.sync.merge.history

import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.identity.identity

/** 按歌查播放历史的删除记录，同步合并和恢复备份用同一套对应规则 */
class SyncRecentPlayDeletionIndex(deletions: List<SyncRecentPlayDeletion>) {
    private val records = SyncRecentPlayMerger.mergeRecentPlayDeletions(deletions, emptyList())
        .associateBy { it.identity().stableKey() }

    /** 可能有两条：旧版本留下的删除记录用的是没有整理过的编号 */
    fun of(song: SyncSong): List<SyncRecentPlayDeletion> =
        setOf(song.identity().stableKey(), SongIdentity(song.id, song.album, song.mediaUri).stableKey())
            .mapNotNull(records::get)
}
