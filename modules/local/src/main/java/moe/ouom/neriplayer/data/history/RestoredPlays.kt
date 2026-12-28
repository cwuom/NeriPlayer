package moe.ouom.neriplayer.data.history

import moe.ouom.neriplayer.data.identity.YOUTUBE_MUSIC_IDENTITY_ALBUM
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import moe.ouom.neriplayer.data.sync.merge.history.SyncRecentPlayDeletionIndex

/** [history] 从新到旧排好；[outlived] 是已经不作数、可以从本机清掉的删除记录 */
internal class RestoredHistory(val history: List<PlayedEntry>, val outlived: Set<SyncRecentPlayDeletion>)

/**
 * 把备份里的历史并进现有的历史 [current]。
 *
 * 备份之后从历史里删掉的歌，播放时间要挪到删除之后，不然下次同步又会被删掉。
 * 删除记录可能已经传到别的设备，只清掉本机的不够。
 *
 * 备份里的歌先后顺序不能变，排在它后面听的也跟着往后让；时间本来就更晚的不动，重复恢复也就不会一直往后推。
 * 备份里没有的歌一律不动：时间改晚了，别的设备上还没传过来的删除就不作数了
 */
internal fun List<PlayedEntry>.restoreInto(
    current: List<PlayedEntry>,
    deletions: List<SyncRecentPlayDeletion>
): RestoredHistory {
    val merged = (withKnownYouTubeLabels(current) + current).sortedByDescending { it.playedAt }.distinctBy { it.identityKey().stableKey() }
    if (deletions.isEmpty()) return RestoredHistory(merged, emptySet())
    val index = SyncRecentPlayDeletionIndex(deletions)
    val restoredKeys = mapTo(HashSet()) { it.identityKey().stableKey() }
    val outlived = LinkedHashSet<SyncRecentPlayDeletion>()
    var latest = Long.MIN_VALUE
    val history = merged.asReversed().map { entry ->
        if (entry.identityKey().stableKey() !in restoredKeys) return@map entry
        val records = index.of(entry.toIdentitySong())
        outlived += records
        val floor = records.fold(latest) { time, record -> maxOf(time, record.deletedAt) }
        if (entry.playedAt > floor) return@map entry
        latest = floor.nextMoment()
        entry.copy(playedAt = latest)
    }
    return RestoredHistory(history.asReversed().sortedByDescending { it.playedAt }, outlived)
}

// 同一视频在不同歌单里有各自的历史记录，只有内容标签可以跨记录沿用
internal class YouTubeHistoryLabels {
    private val latest = HashMap<SongIdentity, PlayedEntry>()

    fun remember(key: SongIdentity, entry: PlayedEntry) {
        if (key.album != YOUTUBE_MUSIC_IDENTITY_ALBUM || entry.youtubeContentLabel == null) return
        val previous = latest[key]
        if (previous == null || entry.playedAt > previous.playedAt) latest[key] = entry
    }

    operator fun get(key: SongIdentity): YouTubeContentLabel? = latest[key]?.youtubeContentLabel

    fun isEmpty(): Boolean = latest.isEmpty()
}

private fun List<PlayedEntry>.knownYouTubeLabels(only: SongIdentity? = null): YouTubeHistoryLabels {
    val labels = YouTubeHistoryLabels()
    for (entry in this) {
        if (entry.youtubeContentLabel == null) continue
        val key = entry.toSongItem().identity()
        if (only == null || key == only) labels.remember(key, entry)
    }
    return labels
}

internal fun SongItem.newPlayLabel(current: List<PlayedEntry>): YouTubeContentLabel? {
    if (youtubeContentLabel != null) return youtubeContentLabel
    val key = identity()
    if (key.album != YOUTUBE_MUSIC_IDENTITY_ALBUM) return null
    return current.knownYouTubeLabels(key)[key]
}

// 同步和手动备份都不带内容标签，较新的播放时间不能抹掉本机已知的标签
internal fun List<PlayedEntry>.withKnownYouTubeLabels(current: List<PlayedEntry>): List<PlayedEntry> {
    val known = current.knownYouTubeLabels()
    if (known.isEmpty()) return this
    return map { entry ->
        val label = entry.youtubeContentLabel ?: known[entry.toSongItem().identity()]
        if (label == entry.youtubeContentLabel) entry else entry.copy(youtubeContentLabel = label)
    }
}

internal fun PlayedEntry.identityKey(): SongIdentity = SongIdentity(id, album, localFilePath ?: mediaUri)

/** 只带认歌要用的部分，和同步上传时的写法一致 */
internal fun PlayedEntry.toIdentitySong() = SyncSong(
    id = id,
    album = album,
    mediaUri = LocalSongSupport.sanitizeMediaUriForSync(mediaUri),
    channelId = channelId,
    audioId = audioId,
    subAudioId = subAudioId
)
