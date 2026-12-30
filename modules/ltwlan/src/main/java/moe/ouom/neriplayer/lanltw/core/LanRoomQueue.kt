package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.lanSharedCoverUrl
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.protocol.LanCodec
import moe.ouom.neriplayer.lanltw.protocol.LanQueueTransfer

internal data class LanQueueChange(
    val state: LanQueueState? = null,
    val error: String? = null,
    val play: Boolean = false,
    val currentChanged: Boolean = false,
    val pause: Boolean = false,
    val sourceIssue: String? = null
)

internal class LanRoomQueue {
    var state: LanQueueState? = null
        private set
    private val emptyQueue = LanQueueState(acceptsBatch = true)
    private var nextId = 0L
    private var shuffleRestore: List<String>? = null
    private val idPattern = Regex("[0-9a-z]{1,13}")
    private val mutations: Map<String, (LanQueueEdit, List<ListenTogetherTrack>, LanQueueState) -> LanQueueState?> = mapOf(
        "INITIAL" to ::replacement,
        "REPLACE" to ::replacement,
        "SELECT" to { edit, _, before -> select(edit, before) },
        "STEP" to { edit, _, before -> step(edit, before) },
        "REPLACE_CURRENT" to { _, tracks, before -> replaceCurrent(tracks, before) },
        "INSERT" to ::insert,
        "MOVE" to { edit, _, before -> move(edit, before) },
        "REMOVE" to { edit, _, before -> remove(edit, before) },
        "REORDER" to { edit, _, before -> reorder(edit, before) },
        "MODE" to { edit, _, before -> mode(edit, before) }
    )

    fun edit(edit: LanQueueEdit, host: Boolean, allowed: Boolean): LanQueueChange {
        val before = state ?: emptyQueue
        admissionError(edit, host, allowed, before)?.let { return rejected(it) }
        sourceIssue(edit.tracks, host, before)?.let { return LanQueueChange(error = "SOURCE", sourceIssue = it) }
        val tracks = edit.tracks.map(::cleanTrack)
        return mutate(edit, tracks, before)
    }

    private fun admissionError(edit: LanQueueEdit, host: Boolean, allowed: Boolean, before: LanQueueState): String? {
        if (!authorized(edit, host, allowed)) return "DENIED"
        if (edit.tracks.size > MAX_ENTRIES || edit.ids.size > MAX_ENTRIES) return "QUEUE_LIMIT"
        if (!validRevision(edit, before)) return "STALE"
        if (!validShape(edit)) return "INVALID"
        return null
    }

    private fun authorized(edit: LanQueueEdit, host: Boolean, allowed: Boolean) =
        host || (allowed && edit.type != "INITIAL")

    private fun validRevision(edit: LanQueueEdit, before: LanQueueState): Boolean =
        edit.baseRevision in 0..before.revision &&
            (edit.type !in setOf("INITIAL", "REPLACE", "REORDER") || edit.baseRevision == before.revision)

    private fun validShape(edit: LanQueueEdit): Boolean =
        validReferences(edit) && edit.repeatMode in setOf(null, 0, 1, 2) &&
            edit.requestId?.let(LanCodec::validQueueRequestId) != false

    private fun validReferences(edit: LanQueueEdit): Boolean =
        (edit.ids + listOfNotNull(edit.targetId, edit.anchorId)).all(idPattern::matches)

    private fun mutate(edit: LanQueueEdit, tracks: List<ListenTogetherTrack>, before: LanQueueState): LanQueueChange {
        val restore = shuffleRestore
        val changed = mutations[edit.type]?.invoke(edit, tracks, before) ?: return rejected(mutationError(edit))
        val committed = changed.copy(revision = before.revision + 1)
        if (!fitsSnapshot(committed)) {
            shuffleRestore = restore
            return rejected("QUEUE_LIMIT")
        }
        state = committed
        return playbackChange(edit, before, committed)
    }

    private fun mutationError(edit: LanQueueEdit) =
        if (edit.type in setOf("SELECT", "MOVE", "REORDER")) "STALE" else "INVALID"

    private fun fitsSnapshot(queue: LanQueueState) = queue.entries.size <= MAX_ENTRIES &&
        LanCodec.encode(LanMessage("LAN_QUEUE_STATE", queueState = queue)).toByteArray(Charsets.UTF_8).size <= LanQueueTransfer.MAX_BYTES

    private fun playbackChange(edit: LanQueueEdit, before: LanQueueState, committed: LanQueueState): LanQueueChange {
        val pause = edit.type == "STEP" && stepTarget(edit, before) == null
        return LanQueueChange(committed, play = shouldPlay(edit, before, pause),
            currentChanged = before.currentId != committed.currentId, pause = pause)
    }

    private fun shouldPlay(edit: LanQueueEdit, before: LanQueueState, pause: Boolean): Boolean =
        edit.type in setOf("REPLACE", "REPLACE_CURRENT", "SELECT") || (edit.type == "STEP" && !pause) ||
            (edit.type == "INSERT" && before.entries.isEmpty())

    fun selectTrack(track: ListenTogetherTrack, allowAppend: Boolean): Boolean {
        val before = state ?: emptyQueue
        val previousId = nextId
        val selected = matchingCurrent(before, track) ?: findTrack(before, track.stableKey)
            ?: appendableEntry(before, track, allowAppend) ?: return false
        val entries = appendMissing(before.entries, selected)
        if (commitTrackSelection(before, selected, entries)) return true
        nextId = previousId
        return false
    }

    private fun matchingCurrent(before: LanQueueState, track: ListenTogetherTrack): LanQueueEntry? =
        findEntry(before, before.currentId)?.takeIf { it.track.stableKey == track.stableKey }

    private fun appendableEntry(before: LanQueueState, track: ListenTogetherTrack, allowed: Boolean): LanQueueEntry? =
        if (allowed && before.entries.size < MAX_ENTRIES) entry(track) else null

    private fun appendMissing(entries: List<LanQueueEntry>, selected: LanQueueEntry): List<LanQueueEntry> =
        if (entries.any { it.id == selected.id }) entries else entries + selected

    private fun commitTrackSelection(before: LanQueueState, selected: LanQueueEntry, entries: List<LanQueueEntry>): Boolean {
        if (state != null && before.currentId == selected.id && entries === before.entries) return true
        val committed = before.copy(revision = before.revision + 1, entries = entries, currentId = selected.id)
        if (!fitsSnapshot(committed)) return false
        state = committed
        return true
    }

    fun nextAfterEnd(): LanQueueEntry? {
        val queue = state ?: return null
        val index = currentIndex(queue)
        if (index < 0) return null
        if (queue.repeatMode == 1) return queue.entries[index]
        return queue.entries.getOrNull(index + 1) ?: wrappedEntry(queue, previous = false, force = false)
    }

    fun currentEntry(): LanQueueEntry? = state?.let { findEntry(it, it.currentId) }

    private fun sourceIssue(tracks: List<ListenTogetherTrack>, host: Boolean, before: LanQueueState): String? {
        for ((index, track) in tracks.withIndex()) {
            val reason = trackIssue(track) ?: if (!host && newPrivateTrack(track, before)) "private-source" else null
            if (reason != null) return "reason=$reason index=$index tracks=${tracks.size}"
        }
        return null
    }

    private fun trackIssue(track: ListenTogetherTrack): String? = when {
        !LanRoomPolicy.validIdentity(track) -> "identity"
        !LanRoomPolicy.validMetadata(track) -> "metadata"
        track.artist.length > 512 -> "artist-length"
        (track.album?.length ?: 0) > 512 -> "album-length"
        else -> null
    }

    private fun newPrivateTrack(track: ListenTogetherTrack, before: LanQueueState): Boolean =
        track.channelId in setOf("local", "subsonic") && findTrack(before, track.stableKey) == null

    private fun cleanTrack(track: ListenTogetherTrack) =
        track.copy(mediaUri = null, streamUrl = null, streamUrls = emptyList(), coverUrl = lanSharedCoverUrl(track))

    private fun replacement(edit: LanQueueEdit, tracks: List<ListenTogetherTrack>, before: LanQueueState): LanQueueState? {
        if (edit.type == "INITIAL" && state != null) return null
        val index = replacementIndex(edit, tracks)
        if (!validSelection(tracks, index)) return null
        return replacementState(edit, retainedEntries(tracks, before), index, before)
    }

    private fun replacementIndex(edit: LanQueueEdit, tracks: List<ListenTogetherTrack>) =
        edit.currentIndex ?: if (tracks.isEmpty()) -1 else 0

    private fun validSelection(tracks: List<ListenTogetherTrack>, index: Int) =
        if (tracks.isEmpty()) index == -1 else index in tracks.indices

    private fun retainedEntries(tracks: List<ListenTogetherTrack>, before: LanQueueState): List<LanQueueEntry> {
        val available = availableEntries(before)
        return tracks.map { reusableEntry(available[it.stableKey], it) }
    }

    private fun availableEntries(before: LanQueueState) =
        before.entries.groupBy { it.track.stableKey }.mapValues { it.value.toMutableList() }

    private fun reusableEntry(available: MutableList<LanQueueEntry>?, track: ListenTogetherTrack): LanQueueEntry =
        available?.removeFirstOrNull()?.copy(track = track) ?: entry(track)

    private fun replacementState(edit: LanQueueEdit, entries: List<LanQueueEntry>, index: Int, before: LanQueueState): LanQueueState {
        val selected = entries.getOrNull(index)
        val shuffle = edit.shuffleEnabled ?: before.shuffleEnabled
        shuffleRestore = null
        val ordered = replacementOrder(edit, entries, selected, shuffle)
        return before.copy(entries = ordered, currentId = selected?.id,
            repeatMode = edit.repeatMode ?: before.repeatMode, shuffleEnabled = shuffle)
    }

    private fun replacementOrder(edit: LanQueueEdit, entries: List<LanQueueEntry>, selected: LanQueueEntry?, shuffle: Boolean): List<LanQueueEntry> {
        if (edit.type != "REPLACE" || !shuffle || selected == null) return entries
        return shuffledEntries(entries, selected.id)
    }

    private fun shuffledEntries(entries: List<LanQueueEntry>, currentId: String?): List<LanQueueEntry> {
        shuffleRestore = entries.map { it.id }
        return entries.filter { it.id == currentId } + entries.filterNot { it.id == currentId }.shuffled()
    }

    private fun select(edit: LanQueueEdit, before: LanQueueState): LanQueueState? =
        findEntry(before, edit.targetId)?.let { before.copy(currentId = it.id) }

    private fun step(edit: LanQueueEdit, before: LanQueueState): LanQueueState? {
        if (edit.placement !in setOf("next", "previous", "next_force")) return null
        return stepTarget(edit, before)?.let { before.copy(currentId = it.id) } ?: before
    }

    private fun stepTarget(edit: LanQueueEdit, before: LanQueueState): LanQueueEntry? {
        val index = currentIndex(before)
        if (index < 0) return null
        val previous = edit.placement == "previous"
        val target = if (previous) index - 1 else index + 1
        // 单曲循环只约束自然播完 (见 nextAfterEnd), 手动切歌与本地队列一致在两端回绕
        val wrap = edit.placement == "next_force" || before.repeatMode == 1
        return before.entries.getOrNull(target) ?: wrappedEntry(before, previous, wrap)
    }

    private fun wrappedEntry(queue: LanQueueState, previous: Boolean, force: Boolean): LanQueueEntry? {
        if (!force && queue.repeatMode != 2) return null
        return if (previous) queue.entries.lastOrNull() else queue.entries.firstOrNull()
    }

    private fun replaceCurrent(tracks: List<ListenTogetherTrack>, before: LanQueueState): LanQueueState? {
        val track = tracks.singleOrNull() ?: return null
        val selected = (matchingCurrent(before, track) ?: findTrack(before, track.stableKey))?.copy(track = track) ?: entry(track)
        if (before.entries.isEmpty()) return before.copy(entries = listOf(selected), currentId = selected.id)
        val current = currentIndex(before)
        if (current < 0) return null
        return replacedSelection(before, selected, current)
    }

    private fun replacedSelection(before: LanQueueState, selected: LanQueueEntry, current: Int): LanQueueState {
        val entries = before.entries.toMutableList()
        val existing = entries.indexOfFirst { it.id == selected.id }
        if (existing >= 0 && existing != current) entries.removeAt(existing)
        val target = current - if (existing in 0 until current) 1 else 0
        entries[target] = selected
        return before.copy(entries = entries, currentId = selected.id)
    }

    private fun insert(edit: LanQueueEdit, tracks: List<ListenTogetherTrack>, before: LanQueueState): LanQueueState? {
        if (edit.placement !in setOf("next", "end")) return null
        val track = tracks.singleOrNull() ?: return insertAll(edit, tracks, before)
        val existing = copyToMove(before, track.stableKey)
        if (keepsCurrentSlot(edit, before, existing)) return before
        val added = existing?.copy(track = track) ?: appendableEntry(before, track, allowed = true) ?: return null
        return insertedSelection(edit, before, added)
    }

    /**
     * 一次插入很多首，先后与 [tracks] 一致。正在播放的歌留在原处，队列里已经有的挪到新位置
     *
     * 队列里原来就重复的歌只挪第一份，其余的别人还能按编号操作，与一首一首插入的结果相同
     */
    private fun insertAll(edit: LanQueueEdit, tracks: List<ListenTogetherTrack>, before: LanQueueState): LanQueueState? {
        if (tracks.isEmpty()) return null
        val wanted = exceptPlaying(tracks, before)
        val seen = HashSet<String>()
        val (moved, kept) = before.entries.partition { it.track.stableKey in wanted && seen.add(it.track.stableKey) }
        val added = entriesFor(wanted.values, moved)
        val index = insertionIndex(edit, kept, before.currentId)
        return before.copy(entries = kept.take(index) + added + kept.drop(index),
            currentId = before.currentId ?: added.first().id)
    }

    private fun exceptPlaying(tracks: List<ListenTogetherTrack>, before: LanQueueState): Map<String, ListenTogetherTrack> {
        val playing = findEntry(before, before.currentId)?.track?.stableKey
        return tracks.filter { it.stableKey != playing }.associateBy { it.stableKey }
    }

    /** 挪动的歌沿用原来的编号，各端按编号认得出是同一项 */
    private fun entriesFor(tracks: Collection<ListenTogetherTrack>, moved: List<LanQueueEntry>): List<LanQueueEntry> {
        val reusable = moved.associateBy { it.track.stableKey }
        return tracks.map { track -> reusable[track.stableKey]?.copy(track = track) ?: entry(track) }
    }

    private fun insertionIndex(edit: LanQueueEdit, kept: List<LanQueueEntry>, currentId: String?): Int {
        val anchor = kept.indexOfFirst { it.id == currentId }
        return if (edit.placement == "next" && anchor >= 0) anchor + 1 else kept.size
    }

    /** 同一首歌有好几份时先挪没在播的那份，把在播的挪到队尾会跳过后面所有的歌 */
    private fun copyToMove(queue: LanQueueState, key: String): LanQueueEntry? {
        val copies = queue.entries.filter { it.track.stableKey == key }
        return copies.firstOrNull { it.id != queue.currentId } ?: copies.firstOrNull()
    }

    private fun keepsCurrentSlot(edit: LanQueueEdit, before: LanQueueState, existing: LanQueueEntry?): Boolean =
        edit.placement == "next" && existing != null && existing.id == before.currentId

    private fun insertedSelection(edit: LanQueueEdit, before: LanQueueState, added: LanQueueEntry): LanQueueState {
        val entries = withoutEntry(before.entries, added.id).toMutableList()
        entries.add(insertionIndex(edit, entries, before.currentId), added)
        return before.copy(entries = entries, currentId = before.currentId ?: added.id)
    }

    private fun move(edit: LanQueueEdit, before: LanQueueState): LanQueueState? {
        val selected = findEntry(before, edit.targetId) ?: return null
        if (edit.anchorId == selected.id && edit.placement in setOf("before", "after")) return before
        val entries = withoutEntry(before.entries, selected.id).toMutableList()
        val index = moveIndex(edit, entries)
        if (index < 0) return null
        entries.add(index, selected)
        return before.copy(entries = entries)
    }

    private fun moveIndex(edit: LanQueueEdit, entries: List<LanQueueEntry>): Int = when (edit.placement) {
        "end" -> entries.size
        "prepend" -> 0
        "before", "after" -> relativeMoveIndex(edit, entries)
        else -> -1
    }

    private fun relativeMoveIndex(edit: LanQueueEdit, entries: List<LanQueueEntry>): Int {
        val anchor = entries.indexOfFirst { it.id == edit.anchorId }
        if (anchor < 0) return -1
        return if (edit.placement == "after") anchor + 1 else anchor
    }

    private fun remove(edit: LanQueueEdit, before: LanQueueState): LanQueueState {
        val removed = edit.ids.toSet()
        val entries = before.entries.filterNot { it.id in removed }
        val oldIndex = currentIndex(before)
        val beforeCount = before.entries.take(oldIndex.coerceAtLeast(0)).count { it.id in removed }
        val current = before.currentId?.takeIf { id -> entries.any { it.id == id } }
            ?: entries.getOrNull((oldIndex - beforeCount).coerceIn(0, entries.lastIndex.coerceAtLeast(0)))?.id
        return before.copy(entries = entries, currentId = current)
    }

    private fun reorder(edit: LanQueueEdit, before: LanQueueState): LanQueueState? {
        if (!sameEntrySet(edit.ids, before.entries)) return null
        val byId = before.entries.associateBy { it.id }
        return before.copy(entries = edit.ids.map { byId.getValue(it) })
    }

    private fun sameEntrySet(ids: List<String>, entries: List<LanQueueEntry>) =
        ids.size == entries.size && ids.toSet() == entries.mapTo(HashSet()) { it.id }

    private fun mode(edit: LanQueueEdit, before: LanQueueState): LanQueueState {
        val shuffle = edit.shuffleEnabled ?: before.shuffleEnabled
        val entries = modeOrder(shuffle, before)
        return before.copy(entries = entries, repeatMode = edit.repeatMode ?: before.repeatMode, shuffleEnabled = shuffle)
    }

    private fun modeOrder(shuffle: Boolean, before: LanQueueState): List<LanQueueEntry> {
        if (shuffle == before.shuffleEnabled) return before.entries
        return if (shuffle) shuffledEntries(before.entries, before.currentId) else restoredEntries(before.entries)
    }

    private fun restoredEntries(entries: List<LanQueueEntry>): List<LanQueueEntry> {
        val byId = entries.associateBy { it.id }
        val restored = shuffleRestore.orEmpty().mapNotNull(byId::get)
        shuffleRestore = null
        val restoredIds = restored.mapTo(HashSet()) { it.id }
        return restored + entries.filterNot { it.id in restoredIds }
    }

    private fun currentIndex(queue: LanQueueState) = queue.entries.indexOfFirst { it.id == queue.currentId }
    private fun findEntry(queue: LanQueueState, id: String?) = queue.entries.firstOrNull { it.id == id }
    private fun findTrack(queue: LanQueueState, key: String) = queue.entries.firstOrNull { it.track.stableKey == key }
    private fun withoutEntry(entries: List<LanQueueEntry>, id: String) = entries.filterNot { it.id == id }
    private fun entry(track: ListenTogetherTrack) = LanQueueEntry((++nextId).toString(36), track)
    private fun rejected(code: String) = LanQueueChange(error = code)

    companion object { const val MAX_ENTRIES = LanRoomPolicy.MAX_QUEUE_SONGS }
}
