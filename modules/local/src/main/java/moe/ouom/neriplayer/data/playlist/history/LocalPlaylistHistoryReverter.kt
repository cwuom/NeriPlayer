package moe.ouom.neriplayer.data.playlist.history

import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.sanitizePlaylistName
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistDeleteResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult

enum class LocalPlaylistHistoryRevertStatus {
    /** 全部步骤都已撤销 */
    DONE,
    /** 部分歌曲或歌单之后又被改动过，能撤的已撤 */
    PARTIAL,
    /** 当前状态已经和操作前一致 */
    NOTHING_TO_DO,
    /** 记录已被清理或损坏 */
    MISSING
}

data class LocalPlaylistHistoryRevertResult(
    val status: LocalPlaylistHistoryRevertStatus,
    val appliedSteps: Int = 0,
    val skippedSteps: Int = 0
)

private enum class StepOutcome { APPLIED, SKIPPED, NOOP }

/** 撤销单条记录 */
suspend fun LocalPlaylistRepository.undoHistoryEntry(entryId: Long): LocalPlaylistHistoryRevertResult =
    revertHistoryEntries(listOf(entryId), LocalPlaylistHistoryAction.UNDO)

/**
 * 回退到某条记录之前：从最新往回依次撤销该歌单在这之后的所有操作
 *
 * 已经被撤销过的操作和撤销它的那条互相抵消，两条都跳过，避免把撤销又撤回来
 */
suspend fun LocalPlaylistRepository.rollbackHistoryBefore(entryId: Long, playlistId: Long?): LocalPlaylistHistoryRevertResult {
    val recorder = history ?: return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.MISSING)
    recorder.awaitIdle()
    val targets = selectLocalPlaylistRollbackEntries(recorder.summaries.value, entryId, playlistId)
    if (targets.isEmpty()) return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.NOTHING_TO_DO)
    return revertHistoryEntries(targets, LocalPlaylistHistoryAction.ROLLBACK)
}

fun selectLocalPlaylistRollbackEntries(
    summaries: List<LocalPlaylistHistorySummary>,
    fromEntryId: Long,
    playlistId: Long?
): List<Long> {
    val inRange = summaries.filter { it.id >= fromEntryId && (playlistId == null || playlistId in it.playlistIds) }
    val rangeIds = inRange.mapTo(HashSet()) { it.id }
    return inRange.filterNot { summary ->
        val cancelledByLaterUndo = summary.revertedBy != null && summary.revertedBy in rangeIds
        val undoOfRangeEntry = summary.revertOf.isNotEmpty() && summary.revertOf.all { it in rangeIds }
        cancelledByLaterUndo || undoOfRangeEntry
    }.map { it.id }.sortedDescending()
}

private suspend fun LocalPlaylistRepository.revertHistoryEntries(
    entryIds: List<Long>,
    action: LocalPlaylistHistoryAction
): LocalPlaylistHistoryRevertResult {
    val recorder = history ?: return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.MISSING)
    val entries = entryIds.sortedDescending().mapNotNull { recorder.load(it) }
    if (entries.isEmpty()) return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.MISSING)
    var applied = 0
    var skipped = 0
    // 一次撤销拆成多次提交，同一批次号让记录合并为一条，之后可以整体再撤销
    val hint = LocalPlaylistHistoryHint(action, revertOf = entries.map { it.id }, batchId = recorder.newBatchId())
    withContext(hint) {
        entries.forEach { entry ->
            entry.changes.asReversed().forEach { change ->
                when (revertChange(change)) {
                    StepOutcome.APPLIED -> applied++
                    StepOutcome.SKIPPED -> skipped++
                    StepOutcome.NOOP -> Unit
                }
            }
        }
    }
    recorder.awaitIdle()
    val status = when {
        applied == 0 && skipped == 0 -> LocalPlaylistHistoryRevertStatus.NOTHING_TO_DO
        applied == 0 -> LocalPlaylistHistoryRevertStatus.PARTIAL
        skipped > 0 -> LocalPlaylistHistoryRevertStatus.PARTIAL
        else -> LocalPlaylistHistoryRevertStatus.DONE
    }
    return LocalPlaylistHistoryRevertResult(status, applied, skipped)
}

private fun LocalPlaylistRepository.currentPlaylist(id: Long): LocalPlaylist? = playlists.value.firstOrNull { it.id == id }

private suspend fun LocalPlaylistRepository.revertChange(change: LocalPlaylistHistoryChange): StepOutcome = when {
    change.created -> {
        val playlist = currentPlaylist(change.playlistId)
        if (playlist == null) StepOutcome.NOOP
        else if (deletePlaylistsWithResult(listOf(playlist.id)).isNotEmpty()) StepOutcome.APPLIED
        else StepOutcome.SKIPPED
    }
    change.deleted -> restoreDeletedPlaylistFromHistory(change)
    else -> revertPlaylistEdits(change)
}

private suspend fun LocalPlaylistRepository.restoreDeletedPlaylistFromHistory(change: LocalPlaylistHistoryChange): StepOutcome {
    if (currentPlaylist(change.playlistId) != null) return StepOutcome.NOOP
    val snapshot = change.deletedPlaylist ?: return StepOutcome.SKIPPED
    // 删除后可能新建了同名歌单，恢复时沿用新建歌单的重名规则
    val restored = snapshot.copy(
        name = sanitizePlaylistName(snapshot.name, excludedPlaylistId = snapshot.id),
        songs = snapshot.songs.toMutableList()
    )
    val ok = restoreDeletedPlaylists(listOf(LocalPlaylistDeleteResult(restored, change.deletedIndex.coerceAtLeast(0))))
    return if (ok) StepOutcome.APPLIED else StepOutcome.SKIPPED
}

private suspend fun LocalPlaylistRepository.revertPlaylistEdits(change: LocalPlaylistHistoryChange): StepOutcome {
    if (currentPlaylist(change.playlistId) == null) return StepOutcome.SKIPPED
    val outcomes = listOf(
        revertRename(change),
        revertAddedSongs(change),
        revertRemovedSongs(change),
        revertMoves(change)
    )
    return when {
        StepOutcome.SKIPPED in outcomes -> StepOutcome.SKIPPED
        StepOutcome.APPLIED in outcomes -> StepOutcome.APPLIED
        else -> StepOutcome.NOOP
    }
}

private suspend fun LocalPlaylistRepository.revertRename(change: LocalPlaylistHistoryChange): StepOutcome {
    if (!change.renamed) return StepOutcome.NOOP
    val playlist = currentPlaylist(change.playlistId) ?: return StepOutcome.SKIPPED
    val original = change.nameBefore ?: return StepOutcome.SKIPPED
    if (playlist.name == original) return StepOutcome.NOOP
    // 之后又改过名，说明用户有了新的意图，不强行覆盖
    if (playlist.name != change.nameAfter) return StepOutcome.SKIPPED
    renamePlaylist(change.playlistId, original)
    return StepOutcome.APPLIED
}

private suspend fun LocalPlaylistRepository.revertAddedSongs(change: LocalPlaylistHistoryChange): StepOutcome {
    if (change.added.isEmpty()) return StepOutcome.NOOP
    val playlist = currentPlaylist(change.playlistId) ?: return StepOutcome.SKIPPED
    val keys = change.added.mapTo(HashSet()) { it.key }
    val present = playlist.songs.filter { it.stableKey() in keys }
    if (present.isEmpty()) return StepOutcome.NOOP
    val removed = removeSongsFromPlaylistByIdentityWithResult(change.playlistId, present)
    return if (removed.isEmpty()) StepOutcome.SKIPPED else StepOutcome.APPLIED
}

private suspend fun LocalPlaylistRepository.revertRemovedSongs(change: LocalPlaylistHistoryChange): StepOutcome {
    if (change.removed.isEmpty()) return StepOutcome.NOOP
    val playlist = currentPlaylist(change.playlistId) ?: return StepOutcome.SKIPPED
    val presentKeys = playlist.songs.mapTo(HashSet()) { it.stableKey() }
    // 已经被重新加回的歌不重复插入
    val missing = change.removed.filter { it.key !in presentKeys }
    if (missing.isEmpty()) return StepOutcome.NOOP
    if (FavoritesPlaylist.isSystemPlaylist(playlist, context)) {
        // 收藏走专用入口，才能补齐收藏同步需要的成员令牌
        missing.forEach { addToFavorites(it.song) }
        return StepOutcome.APPLIED
    }
    val restored = restoreDeletedSongs(
        missing.map { LocalPlaylistSongDeleteResult(change.playlistId, it.song, it.index) }
    )
    return if (restored) StepOutcome.APPLIED else StepOutcome.SKIPPED
}

private suspend fun LocalPlaylistRepository.revertMoves(change: LocalPlaylistHistoryChange): StepOutcome {
    if (change.moves.isEmpty()) return StepOutcome.NOOP
    val playlist = currentPlaylist(change.playlistId) ?: return StepOutcome.SKIPPED
    val currentKeys = playlist.songs.map { it.stableKey() }
    val target = applyHistoryMoves(currentKeys, change.moves)
    if (target == currentKeys) return StepOutcome.NOOP
    val byKey = playlist.songs.associateBy { it.stableKey() }
    val reordered = reorderSongs(
        playlistId = change.playlistId,
        newOrder = target.mapNotNull { byKey[it]?.identity() },
        expectedOrder = playlist.songs.map { it.identity() }
    )
    return if (reordered) StepOutcome.APPLIED else StepOutcome.SKIPPED
}
