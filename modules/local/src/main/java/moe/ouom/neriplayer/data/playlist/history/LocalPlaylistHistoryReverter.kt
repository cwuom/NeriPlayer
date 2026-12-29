package moe.ouom.neriplayer.data.playlist.history

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.playlist.editing.LocalPlaylistAddUndo
import moe.ouom.neriplayer.data.local.playlist.editing.LocalPlaylistOrdering
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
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
    MISSING,
    /** 要一起回退的记录里有读不出的，为保证一致性什么都没改 */
    UNREADABLE
}

data class LocalPlaylistHistoryRevertResult(
    val status: LocalPlaylistHistoryRevertStatus,
    val appliedSteps: Int = 0,
    val skippedSteps: Int = 0
)

private enum class StepOutcome { APPLIED, SKIPPED, NOOP }

internal class LocalPlaylistHistoryReverter(
    private val context: Context,
    private val history: LocalPlaylistHistoryRecorder?,
    private val state: LocalPlaylistStateStore,
    private val ordering: LocalPlaylistOrdering,
    private val addUndo: LocalPlaylistAddUndo
) {
    /**
     * 撤销单条记录；从某个歌单的视图里撤销时传入该歌单，
     * 共享记录只撤销这个歌单的部分，其他歌单保持不变
     */
    suspend fun undoHistoryEntry(entryId: Long, playlistScope: Long? = null): LocalPlaylistHistoryRevertResult =
        revertHistoryEntries(listOf(entryId), LocalPlaylistHistoryAction.UNDO, playlistScope)

    /**
     * 回退到某条记录之前：从最新往回依次反向应用这之后的每一条记录
     *
     * 每条记录保存的都是那次提交的真实差异（撤销、重做也一样），
     * 所以逐条反向应用就能严格回到起点；撤销链不做抵消简化，重做过的操作也会被正确撤掉。
     * 指定歌单时只反向应用该歌单的那部分变更，同一条记录里的其他歌单不受影响
     */
    suspend fun rollbackHistoryBefore(entryId: Long, playlistId: Long?): LocalPlaylistHistoryRevertResult {
        val recorder = history ?: return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.MISSING)
        recorder.awaitIdle()
        val targets = selectLocalPlaylistRollbackEntries(recorder.summaries.value, entryId, playlistId)
        if (targets.isEmpty()) return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.NOTHING_TO_DO)
        return revertHistoryEntries(targets, LocalPlaylistHistoryAction.ROLLBACK, playlistId)
    }

    /**
     * 删歌后马上在提示条上撤销，也记成撤销了那次删除
     *
     * 恢复的歌会换新的成员标识，有了这层关系，之后撤销最初的加歌才认得出它们
     */
    suspend fun restoreJustDeletedSongs(deleteResults: List<LocalPlaylistSongDeleteResult>): Boolean {
        val removal = deleteResults.firstOrNull()?.let { history?.removalOf(it) }
            ?: return ordering.restoreDeletedSongs(deleteResults)
        val hint = LocalPlaylistHistoryHint(
            LocalPlaylistHistoryAction.UNDO,
            revertOf = listOf(removal),
            revertScope = deleteResults.first().playlistId
        )
        return withContext(hint) { ordering.restoreDeletedSongs(deleteResults) }
    }

    private suspend fun revertHistoryEntries(
        entryIds: List<Long>,
        action: LocalPlaylistHistoryAction,
        playlistScope: Long? = null
    ): LocalPlaylistHistoryRevertResult {
        val recorder = history ?: return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.MISSING)
        val loaded = entryIds.sortedDescending().map { recorder.load(it) }
        // 跳过读不出的一条再回退更早的，会在缺一步的状态上反向应用并报告成功，所以先全部读出再动手
        val entries = loaded.filterNotNull()
        if (entries.size != loaded.size) {
            NPLogger.w(TAG, "playlist history $action stopped: only ${entries.size} of ${loaded.size} records are readable")
        }
        if (entries.isEmpty()) return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.MISSING)
        if (entries.size != loaded.size) return LocalPlaylistHistoryRevertResult(LocalPlaylistHistoryRevertStatus.UNREADABLE)
        var applied = 0
        var skipped = 0
        // 一次撤销拆成多次提交，同一批次号让记录合并为一条，之后可以整体再撤销
        val hint = LocalPlaylistHistoryHint(
            action,
            revertOf = entries.map { it.id },
            batchId = recorder.newBatchId(),
            revertScope = playlistScope
        )
        fun count(outcome: StepOutcome) {
            when (outcome) {
                StepOutcome.APPLIED -> applied++
                StepOutcome.SKIPPED -> skipped++
                StepOutcome.NOOP -> Unit
            }
        }
        // 反向计算（移动回放、按原下标放回）可能涉及整张大歌单，不能跑在调用方的主线程上
        withContext(hint + Dispatchers.Default) {
            entries.forEach { entry ->
                val undo = LocalPlaylistSingleUndo(entry).takeIf { action == LocalPlaylistHistoryAction.UNDO }
                val scoped = entry.changes.filter { playlistScope == null || it.playlistId == playlistScope }
                // 合并记录里每次提交都要按从新到旧单独反向，否则先后删除的歌单会被当成一次删除恢复
                scoped.groupBy { it.commit }.toSortedMap(reverseOrder()).values.forEach { commitChanges ->
                    // 先删掉这次新出现的歌单，记录的删除下标针对的是没有它们的列表；
                    // 一次同步把 [A,B,C] 变成 [X,A,C] 时，先插回 B 再删 X 会得到 [B,A,C]
                    commitChanges.asReversed().filter { it.created }.forEach { change -> count(revertChange(change, undo)) }
                    // 同一次提交删除的多个歌单一起恢复，按原下标从小到大插回，逐个恢复会把顺序弄乱
                    val deleted = commitChanges.filter { it.deleted }
                    if (deleted.isNotEmpty()) count(restoreDeletedPlaylistsFromHistory(deleted, undo))
                    commitChanges.asReversed().filterNot { it.created || it.deleted }.forEach { change -> count(revertChange(change, undo)) }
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
        NPLogger.i(TAG, "playlist history $action: entries=${entries.map { it.id }.take(5)}, total=${entries.size}, " +
            "playlist=$playlistScope, applied=$applied, skipped=$skipped, status=$status")
        return LocalPlaylistHistoryRevertResult(status, applied, skipped)
    }

    private companion object {
        const val TAG = "PlaylistHistory"
    }

    private fun currentPlaylist(id: Long): LocalPlaylist? = state.playlists.value.firstOrNull { it.id == id }

    private suspend fun revertChange(change: LocalPlaylistHistoryChange, undo: LocalPlaylistSingleUndo?): StepOutcome = when {
        change.created -> {
            val playlist = currentPlaylist(change.playlistId)
            if (playlist == null) StepOutcome.NOOP
            else if (ordering.deletePlaylistsWithResult(listOf(playlist.id)).isNotEmpty()) StepOutcome.APPLIED
            else StepOutcome.SKIPPED
        }
        change.deleted -> restoreDeletedPlaylistsFromHistory(listOf(change), undo)
        else -> revertPlaylistEdits(change, undo)
    }

    private suspend fun restoreDeletedPlaylistsFromHistory(
        changes: List<LocalPlaylistHistoryChange>,
        undo: LocalPlaylistSingleUndo?
    ): StepOutcome {
        val pending = changes.filter { currentPlaylist(it.playlistId) == null }
        if (pending.isEmpty()) return StepOutcome.NOOP
        // 同批次的名字都要先占住：只看当前状态时，"Mix" 改名成 "Mix_2" 会和同批恢复的 "Mix_2" 撞名
        val batchNames = pending.mapNotNull { change -> change.deletedPlaylist?.let { it.id to it.name.trim().lowercase() } }
        val assigned = HashSet<String>()
        val results = pending.mapNotNull { change ->
            val snapshot = change.deletedPlaylist ?: return@mapNotNull null
            val reserved = batchNames.filter { (id, _) -> id != snapshot.id }.mapTo(HashSet()) { it.second } + assigned
            // 删除后可能新建了同名歌单，恢复时沿用新建歌单的重名规则
            val name = ordering.sanitizePlaylistName(snapshot.name, excludedPlaylistId = snapshot.id, reservedNames = reserved)
            assigned += name.lowercase()
            val restored = snapshot.copy(name = name, songs = snapshot.songs.toMutableList())
            LocalPlaylistDeleteResult(restored, change.deletedIndex.coerceAtLeast(0))
        }
        if (results.isEmpty()) return StepOutcome.SKIPPED
        val ok = ordering.restoreDeletedPlaylists(results)
        results.forEach { undo?.rememberRestored(currentPlaylist(it.playlist.id)) }
        return if (ok && results.size == pending.size) StepOutcome.APPLIED else StepOutcome.SKIPPED
    }

    private suspend fun revertPlaylistEdits(change: LocalPlaylistHistoryChange, undo: LocalPlaylistSingleUndo?): StepOutcome {
        if (currentPlaylist(change.playlistId) == null) return StepOutcome.SKIPPED
        // 记录里删除歌曲的下标基于操作前的完整顺序，必须先把保留下来的歌移回原位再插回被删的歌
        val outcomes = listOf(
            revertRename(change),
            revertAddedSongs(change, undo),
            revertMoves(change),
            revertRemovedSongs(change, undo)
        )
        return when {
            StepOutcome.SKIPPED in outcomes -> StepOutcome.SKIPPED
            StepOutcome.APPLIED in outcomes -> StepOutcome.APPLIED
            else -> StepOutcome.NOOP
        }
    }

    private suspend fun revertRename(change: LocalPlaylistHistoryChange): StepOutcome {
        if (!change.renamed) return StepOutcome.NOOP
        val playlist = currentPlaylist(change.playlistId) ?: return StepOutcome.SKIPPED
        val original = change.nameBefore ?: return StepOutcome.SKIPPED
        if (playlist.name == original) return StepOutcome.NOOP
        // 之后又改过名，说明用户有了新的意图，不强行覆盖
        if (playlist.name != change.nameAfter) return StepOutcome.SKIPPED
        ordering.renamePlaylist(change.playlistId, original)
        return StepOutcome.APPLIED
    }

    private suspend fun revertAddedSongs(change: LocalPlaylistHistoryChange, undo: LocalPlaylistSingleUndo?): StepOutcome {
        if (change.added.isEmpty()) return StepOutcome.NOOP
        if (currentPlaylist(change.playlistId) == null) return StepOutcome.SKIPPED
        val present = songsStillPresent(change)
        if (present.isEmpty()) return StepOutcome.NOOP
        if (undo != null) return takeBackOneAddition(change, undo, present)
        val removed = ordering.removeSongsFromPlaylistByIdentityWithResult(change.playlistId, present)
        return if (removed.isEmpty()) StepOutcome.SKIPPED else StepOutcome.APPLIED
    }

    private fun songsStillPresent(change: LocalPlaylistHistoryChange): List<SongItem> {
        val keys = change.added.mapTo(HashSet()) { it.key }
        return currentPlaylist(change.playlistId)?.songs.orEmpty().filter { it.stableKey() in keys }
    }

    /** 只收回这条记录加的那一次；删掉后又重新加的、别的设备也加过的歌留下，并如实报告只撤销了一部分 */
    private suspend fun takeBackOneAddition(
        change: LocalPlaylistHistoryChange,
        undo: LocalPlaylistSingleUndo,
        present: List<SongItem>
    ): StepOutcome {
        val marks = undo.marksOf(change)
        if (marks.isNotEmpty() && present.any { song -> song.syncMembershipTokens.orEmpty().none { it in marks } }) {
            history?.followLaterReverts(undo.entry.id, change.playlistId, marks)
        }
        addUndo.undoRecordedSongs(change.playlistId, marks, undo.unmarkedSongsOf(change))
        return if (songsStillPresent(change).isEmpty()) StepOutcome.APPLIED else StepOutcome.SKIPPED
    }

    private suspend fun revertRemovedSongs(change: LocalPlaylistHistoryChange, undo: LocalPlaylistSingleUndo?): StepOutcome {
        if (change.removed.isEmpty()) return StepOutcome.NOOP
        val playlist = currentPlaylist(change.playlistId) ?: return StepOutcome.SKIPPED
        val presentKeys = playlist.songs.mapTo(HashSet()) { it.stableKey() }
        // 已经被重新加回的歌不重复插入
        val missing = change.removed.filter { it.key !in presentKeys }
        if (missing.isEmpty()) return StepOutcome.NOOP
        // 收藏也走恢复入口：保留原来的添加时间（按添加日期排序才不会把撤销回来的歌排到最新），同步成员令牌照常换新
        val restored = ordering.restoreDeletedSongs(
            missing.map { LocalPlaylistSongDeleteResult(change.playlistId, it.song, it.index) },
            allowFavorites = FavoritesPlaylist.isSystemPlaylist(playlist, context)
        )
        if (!restored) return StepOutcome.SKIPPED
        undo?.rememberRestored(currentPlaylist(change.playlistId), missing.mapTo(HashSet()) { it.key })
        // 恢复的歌带着旧的添加时间戳，提交时按时间戳重排会把它挤到别处，再按记录位置排一次
        return if (restoreRecordedPositions(change.playlistId, missing)) StepOutcome.APPLIED else StepOutcome.SKIPPED
    }

    /** 期间顺序被别处改过时 reorderSongs 会拒绝写入，返回 false 让撤销如实报告部分完成 */
    private suspend fun restoreRecordedPositions(
        playlistId: Long,
        restored: List<LocalPlaylistHistoryRemovedSong>
    ): Boolean {
        val playlist = currentPlaylist(playlistId) ?: return false
        val currentKeys = playlist.songs.map { it.stableKey() }
        val target = placeAtRecordedIndices(currentKeys, restored.map { it.key to it.index })
        if (target == currentKeys) return true
        val byKey = playlist.songs.associateBy { it.stableKey() }
        return ordering.reorderSongs(
            playlistId = playlistId,
            newOrder = target.mapNotNull { byKey[it]?.identity() },
            expectedOrder = playlist.songs.map { it.identity() }
        )
    }

    private suspend fun revertMoves(change: LocalPlaylistHistoryChange): StepOutcome {
        if (change.moves.isEmpty()) return StepOutcome.NOOP
        val playlist = currentPlaylist(change.playlistId) ?: return StepOutcome.SKIPPED
        val currentKeys = playlist.songs.map { it.stableKey() }
        val target = applyHistoryMoves(currentKeys, change.moves)
        if (target == currentKeys) return StepOutcome.NOOP
        val byKey = playlist.songs.associateBy { it.stableKey() }
        val reordered = ordering.reorderSongs(
            playlistId = change.playlistId,
            newOrder = target.mapNotNull { byKey[it]?.identity() },
            expectedOrder = playlist.songs.map { it.identity() }
        )
        return if (reordered) StepOutcome.APPLIED else StepOutcome.SKIPPED
    }
}

fun selectLocalPlaylistRollbackEntries(
    summaries: List<LocalPlaylistHistorySummary>,
    fromEntryId: Long,
    playlistId: Long?
): List<Long> = summaries
    .filter { it.id >= fromEntryId && (playlistId == null || playlistId in it.playlistIds) }
    .map { it.id }
    .sortedDescending()

/** 把指定的歌按记录的下标从小到大依次放回，下标越界时放到末尾 */
internal fun placeAtRecordedIndices(current: List<String>, placements: List<Pair<String, Int>>): List<String> {
    val placedKeys = placements.mapTo(HashSet()) { it.first }
    val result = current.filterTo(ArrayList(current.size)) { it !in placedKeys }
    placements.filter { it.first in current }.sortedBy { it.second }.forEach { (key, index) ->
        result.add(index.coerceIn(0, result.size), key)
    }
    return result
}
