package moe.ouom.neriplayer.data.playlist.history

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

/** 提示条很快就会收起，要找的那次删除只会在最近几条里 */
private const val RECENT_REMOVALS = 10

/**
 * 单独撤销一条记录时，认出歌单里哪些歌是这条记录加的
 *
 * 每次加歌都有新的成员标识，恢复歌曲也会换新的，所以还要记下这次撤销里刚放回来的歌：
 * 合并记录是从新到旧一步步撤的，更早的步骤要收得回它们
 */
internal class LocalPlaylistSingleUndo(val entry: LocalPlaylistHistoryEntry) {
    private val restored = HashMap<String, HashSet<SyncCausalToken>>()

    /** 从备份恢复的歌为了保持顺序，加入时间一首比一首晚一毫秒，会晚过写下记录的时间 */
    private val latestAddedAt: Long = entry.time +
        if (entry.action == LocalPlaylistHistoryAction.IMPORT_BACKUP) entry.changes.sumOf { it.added.size } else 0

    /** [keys] 为空时整张歌单都是刚恢复的 */
    fun rememberRestored(playlist: LocalPlaylist?, keys: Set<String>? = null) {
        playlist?.songs.orEmpty().forEach { song ->
            val key = song.stableKey()
            if (keys == null || key in keys) restored.getOrPut(key) { HashSet() } += song.syncMembershipTokens.orEmpty()
        }
    }

    fun marksOf(change: LocalPlaylistHistoryChange): MutableSet<SyncCausalToken> =
        change.added.flatMapTo(HashSet()) { it.tokens.orEmpty() + restored[it.key].orEmpty() }

    /** 旧记录没存标识，只认得出之后没再加过、别处也没加过的歌；认不出的留给用户 */
    fun unmarkedSongsOf(change: LocalPlaylistHistoryChange): (SongItem) -> Boolean {
        val keys = change.added.filter { it.tokens.isNullOrEmpty() }.mapTo(HashSet()) { it.key }
        return { song ->
            song.syncMembershipTokens.orEmpty().size <= 1 &&
                (song.membershipAddedAtMs ?: song.addedAt) <= latestAddedAt &&
                song.stableKey() in keys
        }
    }
}

/**
 * 撤销再重做后歌换了标识，但仍是 [entryId] 那一次加的
 *
 * 顺着后来的撤销记录找：它撤掉的那次删除拿走过认得的歌，它放回来的同一首就接着算，新标识补进 [marks]
 */
internal suspend fun LocalPlaylistHistoryRecorder.followLaterReverts(
    entryId: Long,
    playlistId: Long,
    marks: MutableSet<SyncCausalToken>
) {
    val reverts = summaries.value.filter { it.id > entryId && it.revertOf.isNotEmpty() && playlistId in it.playlistIds }
    reverts.sortedBy { it.id }.forEach { revert ->
        val takenOut = revert.revertOf.flatMapTo(HashSet()) { id ->
            changesOf(id, playlistId).flatMap { it.keysTakenOut(marks) }
        }
        if (takenOut.isEmpty()) return@forEach
        changesOf(revert.id, playlistId).flatMap { it.added }
            .filter { it.key in takenOut }
            .flatMapTo(marks) { it.tokens.orEmpty() }
    }
}

/** 删掉 [deleted] 的是哪条记录；没记下来或已经被清掉时是 null */
internal suspend fun LocalPlaylistHistoryRecorder.removalOf(deleted: LocalPlaylistSongDeleteResult): Long? {
    val marks = deleted.song.syncMembershipTokens.orEmpty().toSet()
    awaitIdle()
    return summaries.value.filter { deleted.playlistId in it.playlistIds }.take(RECENT_REMOVALS)
        .firstOrNull { summary -> changesOf(summary.id, deleted.playlistId).any { it.keysTakenOut(marks).isNotEmpty() } }
        ?.id
}

private suspend fun LocalPlaylistHistoryRecorder.changesOf(entryId: Long, playlistId: Long): List<LocalPlaylistHistoryChange> =
    load(entryId)?.changes.orEmpty().filter { it.playlistId == playlistId }

/** 有一个标识不认得，就是别的设备也加过这首歌，放回来以后不再算是那一次加的 */
private fun LocalPlaylistHistoryChange.keysTakenOut(marks: Set<SyncCausalToken>): List<String> {
    val songs = removed.map { it.song } + deletedPlaylist?.songs.orEmpty()
    return songs.filter { song -> !song.syncMembershipTokens.isNullOrEmpty() && marks.containsAll(song.syncMembershipTokens.orEmpty()) }
        .map { it.stableKey() }
}
