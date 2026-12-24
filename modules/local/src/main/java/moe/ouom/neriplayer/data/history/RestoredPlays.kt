package moe.ouom.neriplayer.data.history

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.merge.history.SyncRecentPlayDeletionIndex

/** [outlived] 是已经不作数、可以从本机清掉的删除记录 */
internal class RestoredPlays(val entries: List<PlayedEntry>, val outlived: Set<SyncRecentPlayDeletion>)

/**
 * 备份之后从历史里删掉的歌，播放时间挪到删除之后，不然下次同步又会被删掉。
 * 删除记录可能已经传到别的设备，只清掉本机的不够。挪动后先后顺序不变
 */
internal fun List<PlayedEntry>.outliveDeletions(
    deletions: List<SyncRecentPlayDeletion>,
    current: List<PlayedEntry>
): RestoredPlays {
    if (deletions.isEmpty()) return RestoredPlays(this, emptySet())
    val index = SyncRecentPlayDeletionIndex(deletions)
    val currentTimes = current.associate { it.identityKey().stableKey() to it.playedAt }
    val outlived = LinkedHashSet<SyncRecentPlayDeletion>()
    var latest = Long.MIN_VALUE
    val entries = sortedByDescending { it.playedAt }.asReversed().map { entry ->
        val records = index.of(entry.toIdentitySong())
        val deletedAt = records.maxOfOrNull { it.deletedAt }
        if (deletedAt == null || deletedAt < entry.playedAt) return@map entry
        outlived += records
        // 历史里那一条本来就比删除新，恢复的不用再挪，重复恢复也就不会一直往后推
        val currentTime = currentTimes[entry.identityKey().stableKey()]
        if (currentTime != null && currentTime > deletedAt) return@map entry
        latest = maxOf(deletedAt, latest) + 1
        entry.copy(playedAt = latest)
    }
    return RestoredPlays(entries.asReversed(), outlived)
}

internal fun PlayedEntry.identityKey(): SongIdentity = SongIdentity(id, album, localFilePath ?: mediaUri)

/** 只带认歌要用的部分，和同步上传时的写法一致 */
private fun PlayedEntry.toIdentitySong() = SyncSong(
    id = id,
    album = album,
    mediaUri = LocalSongSupport.sanitizeMediaUriForSync(mediaUri),
    channelId = channelId,
    audioId = audioId,
    subAudioId = subAudioId
)
