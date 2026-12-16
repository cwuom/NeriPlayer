package moe.ouom.neriplayer.data.playlist.history

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 歌单操作记录的唯一写入者
 *
 * 仓库提交成功后只把前后快照丢进队列，差异计算、压缩和落盘都在这里的单线程里完成，
 * 不占用歌单提交锁，也不会因为记录失败影响歌单本身的保存
 */
class LocalPlaylistHistoryRecorder internal constructor(
    private val store: LocalPlaylistHistoryStore,
    private val limits: LocalPlaylistHistoryLimits = LocalPlaylistHistoryLimits(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis
) {
    private sealed interface Command {
        class Record(
            val before: List<LocalPlaylist>,
            val after: List<LocalPlaylist>,
            val hint: LocalPlaylistHistoryHint?,
            val displayName: (LocalPlaylist) -> String
        ) : Command
        class Flush(val done: CompletableDeferred<Unit>) : Command
        /** playlistId 为空时清空全部 */
        class Clear(val playlistId: Long?, val done: CompletableDeferred<Unit>) : Command
    }

    /** 连续拖动同一歌单时合并成一条记录，保留最早的原顺序 */
    private class ReorderWindow(val entryId: Long, val playlistId: Long, val originalKeys: List<String>, val time: Long)

    private val commands = Channel<Command>(Channel.UNLIMITED)
    private val _summaries = MutableStateFlow<List<LocalPlaylistHistorySummary>>(emptyList())

    /** 最新的在前 */
    val summaries: StateFlow<List<LocalPlaylistHistorySummary>> = _summaries
    private val nextId = AtomicLong(0L)
    private val batchIds = AtomicLong(0L)
    private var reorderWindow: ReorderWindow? = null
    private var lastBatch: Pair<Long, Long>? = null

    init {
        scope.launch {
            loadIndex()
            for (command in commands) {
                try {
                    when (command) {
                        is Command.Record -> record(command)
                        is Command.Flush -> command.done.complete(Unit)
                        is Command.Clear -> {
                            val playlistId = command.playlistId
                            if (playlistId == null) {
                                store.clear()
                                _summaries.value = emptyList()
                            } else {
                                clearPlaylist(playlistId)
                            }
                            reorderWindow = null
                            lastBatch = null
                            command.done.complete(Unit)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // 记录只是辅助能力，失败时保留歌单修改本身，只丢这一条记录
                    NPLogger.e(TAG, "playlist history write failed", error)
                    if (command is Command.Flush) command.done.complete(Unit)
                    // 清空是用户主动操作，失败要让界面知道并提示重试
                    if (command is Command.Clear) command.done.completeExceptionally(error)
                }
            }
        }
    }

    fun newBatchId(): Long = clock() * 1000 + batchIds.incrementAndGet() % 1000

    internal fun record(
        before: List<LocalPlaylist>,
        after: List<LocalPlaylist>,
        hint: LocalPlaylistHistoryHint?,
        displayName: (LocalPlaylist) -> String
    ) {
        commands.trySend(Command.Record(before, after, hint, displayName))
    }

    /** 等待已提交的操作全部落盘，撤销前调用，保证读到的是最新记录 */
    suspend fun awaitIdle() {
        val done = CompletableDeferred<Unit>()
        commands.send(Command.Flush(done))
        done.await()
    }

    /** 当前最新一条记录的 id；修改前取一次，修改后据此确认记录确实是这次写入的 */
    suspend fun latestEntryId(): Long? {
        awaitIdle()
        return _summaries.value.maxOfOrNull { it.id }
    }

    /**
     * [boundary] 之后新写入的、指定歌单和操作的记录
     *
     * 写记录失败只记日志不报错，只按操作类型找会误认更早的同类记录；记录 id 单调递增，用边界排除旧记录
     */
    suspend fun entryRecordedAfter(boundary: Long?, action: LocalPlaylistHistoryAction, playlistId: Long): Long? {
        awaitIdle()
        return _summaries.value.firstOrNull {
            (boundary == null || it.id > boundary) && it.action == action && playlistId in it.playlistIds
        }?.id
    }

    suspend fun load(entryId: Long): LocalPlaylistHistoryEntry? {
        awaitIdle()
        return withContext(Dispatchers.IO) { store.readEntry(entryId) }
    }

    /** 传入歌单 id 时只清空该歌单相关的记录，其他歌单的记录保留 */
    suspend fun clear(playlistId: Long? = null) {
        val done = CompletableDeferred<Unit>()
        commands.send(Command.Clear(playlistId, done))
        done.await()
    }

    /**
     * 只涉及这个歌单的记录整条删除；同时涉及多个歌单的记录（例如批量删除）
     * 只去掉这个歌单的部分，其余歌单仍能从记录里撤销
     */
    private fun clearPlaylist(playlistId: Long) {
        var next = _summaries.value
        val removedIds = ArrayList<Long>()
        next.filter { playlistId in it.playlistIds }.forEach { summary ->
            val remaining = summary.playlistIds.filterNot { it == playlistId }
            val entry = if (remaining.isEmpty()) null else store.readEntry(summary.id)
            val kept = entry?.changes?.filterNot { it.playlistId == playlistId }.orEmpty()
            next = if (entry == null || kept.isEmpty()) {
                removedIds += summary.id
                next.filterNot { it.id == summary.id }
            } else {
                // 单条记录原子改写；索引写失败时这些记录只是少了该歌单的部分，仍然一致
                val rewritten = entry.copy(changes = kept)
                val size = store.writeEntry(rewritten)
                next.map {
                    if (it.id == summary.id) {
                        rewritten.toSummary(size).copy(revertedBy = it.revertedBy, partiallyRevertedBy = it.partiallyRevertedBy)
                    } else {
                        it
                    }
                }
            }
        }
        // 先提交索引再删文件：索引失败时被删记录仍完整可用，多余文件下次启动按孤儿清理
        store.writeIndex(next)
        _summaries.value = next
        removedIds.forEach(store::deleteEntry)
    }

    private fun loadIndex() {
        val indexed = runCatching { store.readIndex() }.logFallback(TAG) { "Failed to read playlist history index" }.getOrNull()
        val rebuilt = indexed == null
        if (rebuilt) NPLogger.w(TAG, "playlist history index unreadable, rebuilding from entries")
        val loaded = indexed ?: runCatching { store.rebuildIndexFromEntries() }
            .logFailure(TAG) { "Failed to rebuild playlist history, older records are lost" }.getOrDefault(emptyList())
        val kept = pruneLocalPlaylistHistory(loaded, limits, clock())
        runCatching { store.deleteOrphans(kept.mapTo(HashSet()) { it.id }) }
        if (rebuilt || kept.size != loaded.size) runCatching { store.writeIndex(kept) }.logFailure(TAG) { "Failed to rewrite playlist history index" }
        NPLogger.d(TAG, "playlist history loaded: entries=${kept.size}, pruned=${loaded.size - kept.size}, rebuilt=$rebuilt")
        _summaries.value = kept
        nextId.set(maxOf(kept.maxOfOrNull { it.id } ?: 0L, clock()))
    }

    private fun record(command: Command.Record) {
        val changes = diffLocalPlaylists(command.before, command.after, command.displayName)
        if (changes.isEmpty()) return
        val hint = command.hint
        val now = clock()
        val action = hint?.action ?: inferLocalPlaylistHistoryAction(changes)

        if (tryMergeBatch(hint, changes, now)) return
        val fromSync = hint?.fromSync == true
        if (!fromSync && action == LocalPlaylistHistoryAction.REORDER && tryCoalesceReorder(command, changes, now)) return

        val entry = LocalPlaylistHistoryEntry(
            id = nextEntryId(now),
            time = now,
            action = action,
            changes = changes,
            revertOf = hint?.revertOf.orEmpty(),
            fromSync = fromSync,
            revertScope = hint?.revertScope
        )
        persist(entry, replacing = null)
        hint?.batchId?.let { lastBatch = it to entry.id } ?: run { lastBatch = null }
        reorderWindow = if (!fromSync && action == LocalPlaylistHistoryAction.REORDER && changes.size == 1) {
            val playlistId = changes.single().playlistId
            command.before.firstOrNull { it.id == playlistId }
                ?.let { ReorderWindow(entry.id, playlistId, it.songs.map { song -> song.stableKey() }, now) }
        } else {
            null
        }
    }

    /** 一次撤销或回退可能拆成多次提交，同一批次合并为一条，方便整体再撤销 */
    private fun tryMergeBatch(
        hint: LocalPlaylistHistoryHint?,
        changes: List<LocalPlaylistHistoryChange>,
        now: Long
    ): Boolean {
        val batchId = hint?.batchId ?: return false
        val (lastBatchId, entryId) = lastBatch ?: return false
        if (lastBatchId != batchId) return false
        val existing = store.readEntry(entryId) ?: return false
        val commit = (existing.changes.maxOfOrNull { it.commit } ?: -1) + 1
        val tagged = changes.map { it.copy(commit = commit) }
        persist(existing.copy(time = now, changes = existing.changes + tagged), replacing = entryId)
        reorderWindow = null
        return true
    }

    private fun tryCoalesceReorder(
        command: Command.Record,
        changes: List<LocalPlaylistHistoryChange>,
        now: Long
    ): Boolean {
        val window = reorderWindow ?: return false
        val change = changes.singleOrNull() ?: return false
        val latest = _summaries.value.firstOrNull() ?: return false
        if (change.playlistId != window.playlistId || latest.id != window.entryId || latest.revertedBy != null) return false
        if (now - window.time > REORDER_MERGE_WINDOW_MS || change.added.isNotEmpty() || change.removed.isNotEmpty()) return false
        val after = command.after.firstOrNull { it.id == window.playlistId } ?: return false
        val afterKeys = after.songs.map { it.stableKey() }
        if (afterKeys.toHashSet() != window.originalKeys.toHashSet()) return false
        val existing = store.readEntry(window.entryId) ?: return false
        val mergedMoves = computeHistoryMoves(window.originalKeys, afterKeys)
        if (mergedMoves.isEmpty()) {
            // 拖回了原位，等于什么都没做，连同之前那条一起去掉
            removeEntry(window.entryId)
            reorderWindow = null
            return true
        }
        val mergedChange = existing.changes.single().copy(
            nameAfter = change.nameAfter,
            moves = mergedMoves,
            movedCount = mergedMoves.size
        )
        persist(existing.copy(time = now, changes = listOf(mergedChange)), replacing = window.entryId)
        reorderWindow = ReorderWindow(window.entryId, window.playlistId, window.originalKeys, now)
        return true
    }

    private fun persist(entry: LocalPlaylistHistoryEntry, replacing: Long?) {
        val size = store.writeEntry(entry)
        val summary = entry.toSummary(size)
        var next = _summaries.value.filterNot { it.id == replacing }
        if (entry.revertOf.isNotEmpty()) {
            val reverted = entry.revertOf.toHashSet()
            next = next.map { if (it.id in reverted) it.markRevertedBy(entry.id, entry.revertScope) else it }
        }
        next = listOf(summary) + next
        val kept = pruneLocalPlaylistHistory(next, limits, entry.time)
        val keptIds = kept.mapTo(HashSet()) { it.id }
        next.filterNot { it.id in keptIds }.forEach { store.deleteEntry(it.id) }
        store.writeIndex(kept)
        _summaries.value = kept
    }

    private fun removeEntry(id: Long) {
        val next = _summaries.value.filterNot { it.id == id }
        store.writeIndex(next)
        store.deleteEntry(id)
        _summaries.value = next
    }

    private fun nextEntryId(now: Long): Long = nextId.updateAndGet { previous -> maxOf(previous + 1, now) }

    private companion object {
        const val TAG = "PlaylistHistory"
        const val REORDER_MERGE_WINDOW_MS = 2 * 60 * 1000L
    }
}

internal fun inferLocalPlaylistHistoryAction(changes: List<LocalPlaylistHistoryChange>): LocalPlaylistHistoryAction = when {
    changes.any { it.created } -> LocalPlaylistHistoryAction.CREATE
    changes.any { it.deleted } -> LocalPlaylistHistoryAction.DELETE
    changes.all { it.renamed && it.added.isEmpty() && it.removed.isEmpty() && it.moves.isEmpty() } ->
        LocalPlaylistHistoryAction.RENAME
    changes.all { it.removed.isNotEmpty() && it.added.isEmpty() } -> LocalPlaylistHistoryAction.REMOVE_SONGS
    changes.all { it.added.isNotEmpty() && it.removed.isEmpty() } -> LocalPlaylistHistoryAction.ADD_SONGS
    changes.all { it.added.isEmpty() && it.removed.isEmpty() && it.moves.isNotEmpty() } -> LocalPlaylistHistoryAction.REORDER
    else -> LocalPlaylistHistoryAction.EDIT
}

internal fun LocalPlaylistHistoryEntry.toSummary(sizeBytes: Long): LocalPlaylistHistorySummary {
    val renamed = changes.firstOrNull { it.renamed }
    val sample = changes.asSequence().flatMap { change ->
        change.added.asSequence().map { it.name } +
            change.removed.asSequence().map { it.song.customName ?: it.song.name } +
            change.deletedPlaylist?.songs.orEmpty().asSequence().map { it.customName ?: it.name }
    }.filter { it.isNotBlank() }.distinct().take(SUMMARY_SAMPLE_SONGS).toList()
    return LocalPlaylistHistorySummary(
        id = id,
        time = time,
        action = action,
        playlistIds = changes.map { it.playlistId }.distinct(),
        playlistNames = changes.map { it.displayName }.distinct(),
        renamedFrom = renamed?.nameBefore,
        renamedTo = renamed?.nameAfter,
        addedCount = changes.sumOf { it.added.size },
        removedCount = changes.sumOf { it.removed.size + (it.deletedPlaylist?.songs?.size ?: 0) },
        movedCount = changes.sumOf { it.movedCount },
        sampleSongs = sample,
        revertOf = revertOf,
        sizeBytes = sizeBytes,
        fromSync = fromSync,
        createdPlaylistIds = changes.filter { it.created }.map { it.playlistId }
    )
}

private const val SUMMARY_SAMPLE_SONGS = 3
