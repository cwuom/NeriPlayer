package moe.ouom.neriplayer.kmp.library

import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.engine.playlist.PlaylistMove
import moe.ouom.neriplayer.engine.playlist.PlaylistMoves
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded

@Serializable
enum class PlaylistAction { CREATE, DELETE, RENAME, ADD_SONGS, REMOVE_SONGS, REORDER, INSERT, APPLY_SORT, IMPORT, EDIT, UNDO, ROLLBACK }

/** 操作记录里的一条 */
data class PlaylistChange(
    val id: Long,
    val time: Long,
    val action: PlaylistAction,
    val playlistIds: List<Long>,
    val playlistNames: List<String>,
    val renamedFrom: String,
    val renamedTo: String,
    val addedCount: Int,
    val removedCount: Int,
    val movedCount: Int,
    /** 几首歌名，列表里预览用 */
    val samples: List<String>,
    /** 云同步带来的，不是在这台设备上操作的 */
    val fromSync: Boolean,
    val isReverted: Boolean,
    /** 撤销了它的那条记录，重做就是撤销那一条；没有时为 0 */
    val revertingId: Long,
    /** 回退到它之前要反向执行几条 */
    val rollbackSteps: Int,
    /** 回退记录一共撤掉了几条 */
    val revertedCount: Int,
    /** 撤销或重做的是哪一步；最初那条已被清理时为空 */
    val origin: PlaylistChange?,
    val isRedo: Boolean
)

/** 每一行是 `歌名 · 歌手` */
data class PlaylistChangeSongs(val added: List<String>, val removed: List<String>, val moved: List<String>)

enum class RevertOutcome {
    DONE,
    /** 有些内容之后又改过，能撤的已经撤了 */
    PARTIAL,
    NOTHING_TO_DO,
    /** 记录已经清理掉了 */
    MISSING
}

@Serializable
internal data class ChangeSummary(
    val id: Long,
    val time: Long,
    val action: PlaylistAction,
    val playlistIds: List<Long>,
    val playlistNames: List<String>,
    val renamedFrom: String? = null,
    val renamedTo: String? = null,
    val addedCount: Int = 0,
    val removedCount: Int = 0,
    val movedCount: Int = 0,
    val samples: List<String> = emptyList(),
    val fromSync: Boolean = false,
    val created: List<Long> = emptyList(),
    val revertOf: List<Long> = emptyList(),
    /** 只撤销了某一张歌单的部分时记下是哪张 */
    val scope: Long? = null,
    val revertedBy: Long? = null,
    val revertedWithin: Map<Long, Long> = emptyMap()
) {
    /** 在某张歌单的页面里，只撤过这张歌单的也算撤销了 */
    fun revertedByIn(playlistId: Long): Long? = listOfNotNull(revertedBy, revertedWithin[playlistId]).maxOrNull()

    fun markReverted(by: Long, within: Long?): ChangeSummary =
        if (within == null || playlistIds.all { it == within }) copy(revertedBy = by) else copy(revertedWithin = revertedWithin + (within to by))
}

@Serializable
internal data class PlaylistDiff(
    val playlistId: Long,
    val nameBefore: String? = null,
    val nameAfter: String? = null,
    /** 被删的歌单原来排第几 */
    val place: Int = 0,
    val createdAt: Long = 0,
    val added: List<AddedSong> = emptyList(),
    val removed: List<RemovedSong> = emptyList(),
    val moves: List<MovedSong> = emptyList(),
    /** 编号是从备份里接过来的，别的设备上可能就有这一张。撤销时只从这台设备拿掉 */
    val isAdopted: Boolean = false
) {
    val isCreated: Boolean get() = nameBefore == null
    val isDeleted: Boolean get() = nameAfter == null
    val isRenamed: Boolean get() = !isCreated && !isDeleted && nameBefore != nameAfter
    val isEmpty: Boolean get() = nameBefore == nameAfter && added.isEmpty() && removed.isEmpty() && moves.isEmpty()
}

/**
 * [joinedAt] 和 [tokens] 认得出是哪一次加的：删掉再加的时间和编号都是新的，撤销了又重做的沿用原来的时间。
 * 别的设备后来也加过时，靠加入编号分开。早期的记录里这两样都没有
 */
@Serializable
internal data class AddedSong(val key: String, val title: String, val artist: String, val joinedAt: Long? = null, val tokens: String? = null)

@Serializable
internal data class RemovedSong(val song: Song, val index: Int, val joinedAt: Long, val sync: String? = null)

@Serializable
internal data class MovedSong(val key: String, val previousKey: String? = null, val index: Int)

/** 改动前后各取一份，两份一比就知道这次操作做了什么 */
internal class PlaylistState(val id: Long, val name: String, val place: Int, val createdAt: Long, val items: List<Item>) {
    class Item(val key: String, val joinedAt: Long, val tokens: String, val sync: ByteArray?)

    val keys: List<String> = items.map { it.key }
}

/** [ids] 为空时取全部歌单 */
internal fun Database.Session.playlistStates(ids: Collection<Long>? = null): List<PlaylistState> {
    val own = query("SELECT id FROM playlists WHERE is_favorites = 0 ORDER BY position, id") { it.getLong(0) }.withIndex().associate { it.value to it.index }
    return query("SELECT id, name, created_at FROM playlists ORDER BY is_favorites DESC, position, id") {
        Triple(it.getLong(0), it.getText(1), it.getLong(2))
    }.filter { ids == null || it.first in ids }.map { (id, name, createdAt) ->
        PlaylistState(id, name, own[id] ?: 0, createdAt, query(
            "SELECT song_key, joined_at, tokens, sync FROM playlist_items WHERE playlist_id = ? ORDER BY position", id
        ) { PlaylistState.Item(it.getText(0), it.getLong(1), it.getText(2), it.blobOrNull(3)) })
    }
}

/** 执行 [block] 并把它对 [ids] 这些歌单的影响记成一条；歌单没有变化时不记 */
internal fun <T> Database.Session.recording(
    ids: Collection<Long>, now: Long, action: PlaylistAction? = null, fromSync: Boolean = false, block: () -> T
): T {
    val before = playlistStates(ids)
    return block().also { recordChange(before, playlistStates(ids), now, action, fromSync) }
}

internal fun Database.Session.recordChange(
    before: List<PlaylistState>,
    after: List<PlaylistState>,
    now: Long,
    action: PlaylistAction? = null,
    fromSync: Boolean = false,
    revertOf: List<Long> = emptyList(),
    scope: Long? = null,
    adopted: Set<Long> = emptySet()
) {
    val diffs = diffPlaylists(before, after).map { if (it.playlistId in adopted) it.copy(isAdopted = true) else it }
    if (diffs.isEmpty()) return
    val kind = action ?: inferAction(diffs)
    if (diffs.any { it.playlistId == Database.FAVORITES_ID }) {
        fun List<PlaylistState>.favorites() = firstOrNull { it.id == Database.FAVORITES_ID }?.keys.orEmpty()
        // 恢复备份里的歌不是用户一首首点的
        onFavoritesChange?.invoke(before.favorites(), after.favorites(), !fromSync && kind != PlaylistAction.IMPORT)
    }
    if (!fromSync && kind == PlaylistAction.REORDER && mergeReorder(before, after, diffs, now)) return
    val id = maxOf(now, (queryOne("SELECT MAX(id) FROM playlist_changes") { if (it.isNull(0)) 0L else it.getLong(0) } ?: 0L) + 1)
    writeChange(summarize(id, now, kind, diffs).copy(fromSync = fromSync, revertOf = revertOf, scope = scope), diffs)
    val reverted = changeSummaries().filter { it.id in revertOf }
    executeEach("UPDATE playlist_changes SET summary = ? WHERE id = ?", reverted) { arrayOf(it.markReverted(id, scope).encode(), it.id) }
    pruneChanges(now)
}

private fun Database.Session.writeChange(summary: ChangeSummary, diffs: List<PlaylistDiff>) = execute(
    "INSERT OR REPLACE INTO playlist_changes(id, happened_at, summary, payload) VALUES (?, ?, ?, ?)",
    summary.id, summary.time, summary.encode(), LenientJson.encodeToString(DIFFS, diffs)
)

private fun Database.Session.diffPlaylists(before: List<PlaylistState>, after: List<PlaylistState>): List<PlaylistDiff> {
    val old = before.associateBy { it.id }
    val new = after.associateBy { it.id }
    return after.mapNotNull { next ->
        val previous = old[next.id]
        val diff = if (previous == null) {
            PlaylistDiff(next.id, nameAfter = next.name, added = next.items.map { addedSong(it) })
        } else {
            val kept = previous.keys.toHashSet().apply { retainAll(next.keys.toHashSet()) }
            PlaylistDiff(
                playlistId = next.id,
                nameBefore = previous.name,
                // “我喜欢的音乐”在每台设备上叫法不同，不算改名
                nameAfter = if (next.id == FAVORITES_ID) previous.name else next.name,
                added = next.items.filter { it.key !in kept }.map { addedSong(it) },
                removed = removedSongs(previous) { it !in kept },
                moves = if (previous.keys == next.keys) emptyList() else PlaylistMoves.between(previous.keys.filter(kept::contains), next.keys.filter(kept::contains))
                    .map { MovedSong(it.key, it.previousKey, it.index) }
            )
        }
        diff.takeUnless { it.isEmpty && !it.isCreated }
    } + before.filter { it.id !in new }.map { gone ->
        PlaylistDiff(gone.id, nameBefore = gone.name, place = gone.place, createdAt = gone.createdAt, removed = removedSongs(gone) { true })
    }
}

private fun Database.Session.addedSong(item: PlaylistState.Item): AddedSong =
    addedSong(item.key).copy(joinedAt = item.joinedAt, tokens = item.tokens.ifEmpty { null })

private fun Database.Session.addedSong(key: String): AddedSong =
    queryOne("SELECT title, artist FROM songs WHERE song_key = ?", key) { AddedSong(key, it.getText(0), it.getText(1)) } ?: AddedSong(key, "", "")

private fun Database.Session.removedSongs(from: PlaylistState, where: (String) -> Boolean): List<RemovedSong> =
    from.items.withIndex().filter { where(it.value.key) }.mapNotNull { (index, item) ->
        query("SELECT payload FROM songs WHERE song_key = ?", item.key, map = ::readSong).firstOrNull()
            ?.let { RemovedSong(it, index, item.joinedAt, item.sync?.let(Base64::encode)) }
    }

private fun inferAction(diffs: List<PlaylistDiff>): PlaylistAction = when {
    diffs.any { it.isCreated } -> PlaylistAction.CREATE
    diffs.any { it.isDeleted } -> PlaylistAction.DELETE
    diffs.all { it.added.isEmpty() && it.removed.isEmpty() && it.moves.isEmpty() } -> PlaylistAction.RENAME
    diffs.all { it.removed.isNotEmpty() && it.added.isEmpty() } -> PlaylistAction.REMOVE_SONGS
    diffs.all { it.added.isNotEmpty() && it.removed.isEmpty() } -> PlaylistAction.ADD_SONGS
    diffs.all { it.added.isEmpty() && it.removed.isEmpty() } -> PlaylistAction.REORDER
    else -> PlaylistAction.EDIT
}

private fun summarize(id: Long, time: Long, action: PlaylistAction, diffs: List<PlaylistDiff>): ChangeSummary {
    val renamed = diffs.firstOrNull { it.isRenamed }
    return ChangeSummary(
        id = id, time = time, action = action,
        playlistIds = diffs.map { it.playlistId },
        playlistNames = diffs.map { it.nameAfter ?: it.nameBefore.orEmpty() }.distinct(),
        renamedFrom = renamed?.nameBefore, renamedTo = renamed?.nameAfter,
        addedCount = diffs.sumOf { it.added.size }, removedCount = diffs.sumOf { it.removed.size }, movedCount = diffs.sumOf { it.moves.size },
        samples = diffs.asSequence().flatMap { diff -> diff.added.asSequence().map { it.title } + diff.removed.asSequence().map { it.song.title } }
            .filter { it.isNotBlank() }.distinct().take(SAMPLE_SONGS).toList(),
        created = diffs.filter { it.isCreated }.map { it.playlistId }
    )
}

/** 连着拖几次只算一条，撤销时一次回到最初的顺序；拖回原位就当没发生过 */
private fun Database.Session.mergeReorder(before: List<PlaylistState>, after: List<PlaylistState>, diffs: List<PlaylistDiff>, now: Long): Boolean {
    val change = diffs.singleOrNull()?.takeIf { !it.isRenamed } ?: return false
    val latest = query("SELECT summary FROM playlist_changes ORDER BY id DESC LIMIT 1") { it.getText(0).toSummary() }.firstOrNull() ?: return false
    if (latest.action != PlaylistAction.REORDER || latest.fromSync || latest.revertedBy != null) return false
    if (latest.playlistIds != listOf(change.playlistId) || now - latest.time > REORDER_WINDOW_MS) return false
    val earlier = changeDiffs(latest.id)?.singleOrNull() ?: return false
    val original = PlaylistMoves.revert(before.single { it.id == change.playlistId }.keys, earlier.moves.toMoves())
    val moves = PlaylistMoves.between(original, after.single { it.id == change.playlistId }.keys)
    if (moves.isEmpty()) {
        execute("DELETE FROM playlist_changes WHERE id = ?", latest.id)
    } else {
        val merged = listOf(change.copy(moves = moves.map { MovedSong(it.key, it.previousKey, it.index) }))
        writeChange(summarize(latest.id, now, PlaylistAction.REORDER, merged), merged)
    }
    return true
}

/** 最多留 300 条、30 天、8 MB，从最旧的开始清 */
private fun Database.Session.pruneChanges(now: Long) {
    execute("DELETE FROM playlist_changes WHERE happened_at < ?", now - KEPT_MS)
    var bytes = 0L
    val stale = query("SELECT id, LENGTH(CAST(payload AS BLOB)) FROM playlist_changes ORDER BY id DESC") { it.getLong(0) to it.getLong(1) }
        .filterIndexed { index, (_, size) ->
            bytes += size
            index >= KEPT_ENTRIES || (index > 0 && bytes > KEPT_BYTES)
        }
    executeEach("DELETE FROM playlist_changes WHERE id = ?", stale) { arrayOf(it.first) }
}

private fun Database.Session.changeSummaries(): List<ChangeSummary> =
    query("SELECT summary FROM playlist_changes ORDER BY id DESC") { it.getText(0).toSummary() }.filterNotNull()

private fun Database.Session.changeDiffs(id: Long): List<PlaylistDiff>? =
    queryOne("SELECT payload FROM playlist_changes WHERE id = ?", id) { it.getText(0) }
        ?.let { text -> runCatching { LenientJson.decodeFromString(DIFFS, text) }.getOrNull() }

private fun ChangeSummary.encode(): String = LenientJson.encodeToString(ChangeSummary.serializer(), this)
private fun String.toSummary(): ChangeSummary? = runCatching { LenientJson.decodeFromString(ChangeSummary.serializer(), this) }.getOrNull()
private fun List<MovedSong>.toMoves(): List<PlaylistMove> = map { PlaylistMove(it.key, it.previousKey, it.index) }

private val DIFFS = ListSerializer(PlaylistDiff.serializer())
private const val SAMPLE_SONGS = 3
private const val REORDER_WINDOW_MS = 2 * 60_000L
private const val KEPT_ENTRIES = 300
private const val KEPT_MS = 30L * 24 * 3_600_000
private const val KEPT_BYTES = 8L * 1024 * 1024

/**
 * 歌单的操作记录：撤销、重做、回退到某一步。只存在本机。
 *
 * 参数里的歌单编号为 0 时看全部；指定歌单时，一次动了好几张歌单的记录只撤销这一张
 */
class PlaylistHistory internal constructor(private val context: LibraryContext) {
    /** 新的在前 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun list(playlistId: Long): List<PlaylistChange> = guarded {
        val all = context.database.use { changeSummaries() }
        val byId = all.associateBy { it.id }
        val shown = all.filter { playlistId == 0L || playlistId in it.playlistIds }
        shown.mapIndexed { index, summary -> summary.toChange(playlistId, byId, rollbackSteps = index + 1) }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun songs(id: Long, playlistId: Long): PlaylistChangeSongs = guarded {
        context.database.use {
            val diffs = changeDiffs(id).orEmpty().filter { playlistId == 0L || it.playlistId == playlistId }
            PlaylistChangeSongs(
                added = diffs.flatMap { it.added }.map { line(it.title, it.artist) },
                removed = diffs.flatMap { it.removed }.map { line(it.song.title, it.song.artist) },
                moved = diffs.flatMap { it.moves }.map { addedSong(it.key) }.filter { it.title.isNotEmpty() }.map { line(it.title, it.artist) }
            )
        }
    }

    private fun line(title: String, artist: String) = if (artist.isBlank()) title else "$title · $artist"

    /** 撤销这一条会连带删掉的歌单，界面要先问一声 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun deletedByUndo(id: Long, playlistId: Long): List<LocalPlaylist> = guarded {
        context.database.use {
            changeSummaries().firstOrNull { it.id == id }?.created.orEmpty().filter { playlistId == 0L || it == playlistId }.let(::playlistStates)
                .map { LocalPlaylist(it.id, it.name, it.keys.size, emptyList(), 0L) }
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun undo(id: Long, playlistId: Long): RevertOutcome = guarded { revert(listOf(id), PlaylistAction.UNDO, playlistId) }

    /** 回到这一条发生之前，之后的改动全部撤掉 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun rollBack(id: Long, playlistId: Long): RevertOutcome = guarded {
        val ids = context.database.use { changeSummaries() }.filter { it.id >= id && (playlistId == 0L || playlistId in it.playlistIds) }.map { it.id }
        if (id !in ids) RevertOutcome.MISSING else revert(ids, PlaylistAction.ROLLBACK, playlistId)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun clear(playlistId: Long) = guarded {
        context.change {
            if (playlistId == 0L) return@change execute("DELETE FROM playlist_changes")
            changeSummaries().filter { playlistId in it.playlistIds }.forEach { summary ->
                val rest = changeDiffs(summary.id).orEmpty().filter { it.playlistId != playlistId }
                if (rest.isEmpty()) execute("DELETE FROM playlist_changes WHERE id = ?", summary.id)
                else writeChange(
                    summarize(summary.id, summary.time, summary.action, rest).copy(
                        fromSync = summary.fromSync, revertOf = summary.revertOf, scope = summary.scope,
                        revertedBy = summary.revertedBy, revertedWithin = summary.revertedWithin
                    ), rest
                )
            }
        }
    }

    /** 每条记录存的都是那次操作的真实差异，从新到旧逐条反向执行就能严格回到起点 */
    private suspend fun revert(ids: List<Long>, action: PlaylistAction, playlistId: Long): RevertOutcome = context.edit {
        val entries = ids.sortedDescending().map { id -> changeDiffs(id) ?: return@edit RevertOutcome.MISSING }
            .map { diffs -> diffs.filter { playlistId == 0L || it.playlistId == playlistId } }
        val touched = entries.flatten().mapTo(HashSet()) { it.playlistId }
        val before = playlistStates(touched)
        val reverter = PlaylistReverter(this, context.now(), undone = if (action == PlaylistAction.UNDO) ids.single() else null)
        entries.forEach(reverter::revert)
        val adopted = entries.flatten().filter { it.isAdopted }.mapTo(HashSet()) { it.playlistId }
        recordChange(before, playlistStates(touched), context.now(), action, revertOf = ids, scope = playlistId.takeIf { it != 0L }, adopted = adopted)
        reverter.outcome
    }

    private fun ChangeSummary.toChange(playlistId: Long, byId: Map<Long, ChangeSummary>, rollbackSteps: Int): PlaylistChange {
        val chain = generateSequence(this) { step -> step.revertOf.singleOrNull()?.takeIf { step.action == PlaylistAction.UNDO }?.let(byId::get) }.toList()
        val origin = chain.last().takeIf { chain.size > 1 && it.action != PlaylistAction.UNDO }
        return PlaylistChange(
            id = id, time = time, action = action, playlistIds = playlistIds, playlistNames = playlistNames,
            renamedFrom = renamedFrom.orEmpty(), renamedTo = renamedTo.orEmpty(),
            addedCount = addedCount, removedCount = removedCount, movedCount = movedCount, samples = samples, fromSync = fromSync,
            isReverted = isReverted(this, playlistId, byId), revertingId = revertedByIn(playlistId) ?: 0L,
            rollbackSteps = rollbackSteps, revertedCount = revertOf.size,
            origin = origin?.toChange(playlistId, emptyMap(), rollbackSteps = 0), isRedo = chain.size % 2 == 1
        )
    }

    /** 撤销它的那条自己又被撤销了，就等于没撤销 */
    private fun isReverted(summary: ChangeSummary, playlistId: Long, byId: Map<Long, ChangeSummary>): Boolean {
        val by = summary.revertedByIn(playlistId) ?: return false
        return byId[by]?.let { !isReverted(it, playlistId, byId) } ?: true
    }
}

/** 在一个事务里把差异反向执行。之后又改过的部分保持现状，不会覆盖新的内容。[undone] 是单独撤销的那条记录，回退时为空 */
private class PlaylistReverter(private val session: Database.Session, private val now: Long, private val undone: Long?) {
    private var applied = 0
    private var skipped = 0

    val outcome: RevertOutcome
        get() = when {
            skipped > 0 -> RevertOutcome.PARTIAL
            applied == 0 -> RevertOutcome.NOTHING_TO_DO
            else -> RevertOutcome.DONE
        }

    fun revert(diffs: List<PlaylistDiff>) {
        // 先删掉那次新出现的歌单，被删歌单的位置是按没有它们时算的
        val created = diffs.filter { it.isCreated && exists(it.playlistId) }
        val (adopted, own) = created.partition { it.isAdopted }
        session.deletePlaylistRows(own.map { it.playlistId }, now)
        // 留下删除记录的话，下次同步会把别的设备上的原件也删掉
        session.forgetPlaylists(adopted.map { it.playlistId })
        applied += created.size
        diffs.filter { it.isDeleted && !exists(it.playlistId) }.sortedBy { it.place }.forEach(::restorePlaylist)
        diffs.filter { !it.isCreated && !it.isDeleted }.forEach { if (exists(it.playlistId)) revertEdits(it) else skipped++ }
    }

    private fun exists(id: Long) = session.queryOne("SELECT 1 FROM playlists WHERE id = ?", id) { true } == true

    private fun restorePlaylist(diff: PlaylistDiff) = with(session) {
        val order = query("SELECT id FROM playlists WHERE is_favorites = 0 ORDER BY position, id") { it.getLong(0) }.toMutableList()
        execute(
            "INSERT INTO playlists(id, name, position, created_at, updated_at) VALUES (?, ?, 0, ?, ?)",
            diff.playlistId, freePlaylistName(diff.nameBefore.orEmpty(), exceptId = diff.playlistId), diff.createdAt, now
        )
        order.add(diff.place.coerceIn(0, order.size), diff.playlistId)
        executeEach("UPDATE playlists SET position = ? WHERE id = ?", order.withIndex().toList()) { (index, id) -> arrayOf(index + 1L, id) }
        // 删除记录可能来自时钟更快的设备，恢复后的版本要比它新，否则下次同步又会被删掉
        val deletedAt = queryOne("SELECT deleted_at FROM playlist_deletions WHERE playlist_id = ?", diff.playlistId) { it.getLong(0) } ?: 0L
        execute("DELETE FROM playlist_deletions WHERE playlist_id = ?", diff.playlistId)
        putBack(diff.playlistId, diff.removed)
        touchPlaylist(diff.playlistId, maxOf(now, deletedAt + 1))
        applied++
    }

    private fun revertEdits(diff: PlaylistDiff) = with(session) {
        val id = diff.playlistId
        if (diff.isRenamed) revertName(diff)
        val current = playlistKeys(id)
        val present = current.toHashSet()
        val extra = takeBack(id, diff.added.filter { it.key in present })
        val missing = diff.removed.filter { it.song.key !in present }
        // 被删歌曲的位置是按删之前的完整顺序记的，留下的歌要先各回各位
        val gone = extra.toHashSet()
        val order = PlaylistMoves.revert(current.filter { it !in gone }, diff.moves.toMoves()).toMutableList()
        missing.sortedBy { it.index }.forEach { order.add(it.index.coerceIn(0, order.size), it.song.key) }
        putBack(id, missing)
        if (order != playlistKeys(id)) writeOrder(id, order, now)
        if (extra.isNotEmpty() || order != current) applied++
    }

    /** 拿掉 [added]，返回拿掉的那些。回退要严格回到那时的样子；单独撤销只收回那一次，后来又加的、别的设备也加过的都留着 */
    private fun Database.Session.takeBack(id: Long, added: List<AddedSong>): List<String> {
        if (added.isEmpty()) return emptyList()
        val givenBack = undone?.let { songsGivenBack(id, it) }.orEmpty()
        val gone = ArrayList<String>()
        val shared = LinkedHashMap<String, List<SyncCausalToken>>()
        for (song in added) {
            val join = playlistJoin(id, song.key) ?: continue
            val own = if (undone == null) join.tokens else song.tokensIn(join, undone, givenBack[song.key].orEmpty()) ?: continue
            if (own.size == join.tokens.size) gone += song.key else if (own.isNotEmpty()) shared[song.key] = own
        }
        skipped += added.size - gone.size
        if (gone.isNotEmpty()) removeItems(id, gone, now)
        takeBackTokens(id, shared, now)
        return gone
    }

    /** [record] 之后的撤销和回退放回来的歌。它们换了新编号，仍算原来那一次加的 */
    private fun Database.Session.songsGivenBack(id: Long, record: Long): Map<String, List<AddedSong>> =
        changeSummaries().filter { it.id > record && it.revertOf.isNotEmpty() && id in it.playlistIds }
            .flatMap { changeDiffs(it.id).orEmpty() }.filter { it.playlistId == id }.flatMap { it.added }.groupBy { it.key }

    /** 现在这一首有哪几个编号是那一次加入留下的，后来重新加的是 null */
    private fun AddedSong.tokensIn(join: PlaylistJoin, record: Long, givenBack: List<AddedSong>): List<SyncCausalToken>? {
        if (joinedAt == null) return join.tokens.takeIf { it.size <= 1 && join.joinedAt <= record + JOIN_DELAY_MS }
        if (join.joinedAt != joinedAt) return null
        val own = (givenBack.filter { it.joinedAt == joinedAt } + this).flatMap { it.tokens.orEmpty().toMembershipTokens() }
        return join.tokens.filter(own::contains)
    }

    private fun Database.Session.revertName(diff: PlaylistDiff) {
        val name = queryOne("SELECT name FROM playlists WHERE id = ?", diff.playlistId) { it.getText(0) }
        val original = diff.nameBefore ?: return
        when {
            name == original -> Unit
            // 之后又改过名，或者原来的名字已经被别的歌单用了，保持现状
            name != diff.nameAfter || isNameTaken(original, diff.playlistId) -> skipped++
            else -> {
                execute("UPDATE playlists SET name = ?, $NEXT_VERSION WHERE id = ?", original, now, diff.playlistId)
                applied++
            }
        }
    }

    /** 先放在末尾，位置由调用方统一写。文件已经不在的本地歌曲放不回来 */
    private fun Database.Session.putBack(id: Long, removed: List<RemovedSong>) {
        val songs = removed.filter { it.song.relativePath == null || queryOne("SELECT 1 FROM local_songs WHERE song_key = ?", it.song.key) { true } == true }
        skipped += removed.size - songs.size
        if (songs.isEmpty()) return
        // 删掉之后歌曲信息可能更新过，已有的不覆盖
        addMissingSongs(songs.map { it.song })
        val end = queryOne("SELECT COALESCE(MAX(position), 0) FROM playlist_items WHERE playlist_id = ?", id) { it.getLong(0) } ?: 0L
        insertItems(id, songs.sortedBy { it.index }.mapIndexed { index, item ->
            NewItem(item.song, end + index + 1, (now - index).coerceAtLeast(1L), item.joinedAt, item.sync?.let(Base64::decode))
        })
        touchPlaylist(id, now)
    }

    private companion object {
        /** 先记下操作的时间再写歌，歌的时间会晚一点点 */
        const val JOIN_DELAY_MS = 1_000L
    }
}
