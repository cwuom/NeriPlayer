package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import java.util.IdentityHashMap
import java.util.UUID

private const val MAX_REMEMBERED_SOURCES = 4000

private const val TAG = "LAN-Queue"

/** 手动切歌时那一边还有没有歌。单曲循环也在两头绕回去，和房主那边算目标的规则一样 */
internal fun LanQueueState.hasStep(forward: Boolean): Boolean {
    val index = entries.indexOfFirst { it.id == currentId }
    if (index < 0 || entries.size < 2) return false
    return repeatMode != 0 || (if (forward) index < entries.lastIndex else index > 0)
}

/** 本地移动先显示，确认的房间队列与待确认的移动分别保存 */
internal object LanPlayerQueueBinding {
    var onCommand: ((LanQueueEdit) -> Unit)? = null
    var onProjectionChanged: ((List<SongItem>, Int) -> Unit)? = null
    var state: LanQueueState? = null
        private set
    private var songs = emptyList<SongItem>()
    private var projectedState: LanQueueState? = null
    private val pendingMoves = LanQueuePendingMoves()
    val hasPendingMoves: Boolean get() = pendingMoves.hasPending
    private var byEntry = emptyMap<String, SongItem>()
    private var offeredSources = emptyList<SongItem>()
    private val hostSources = LinkedHashMap<String, SongItem>()

    fun remember(songs: List<SongItem>) {
        offeredSources = songs.take(MAX_REMEMBERED_SOURCES)
        for (song in songs) {
            val key = LanPlaybackBinding.track(song)?.stableKey ?: continue
            hostSources.remove(key)
            hostSources[key] = song
        }
        while (hostSources.size > MAX_REMEMBERED_SOURCES) hostSources.remove(hostSources.keys.first())
    }

    fun source(track: ListenTogetherTrack): SongItem? = state?.currentId?.let(byEntry::get)
        ?.takeIf { LanPlaybackBinding.track(it)?.stableKey == track.stableKey }
        ?: hostSources[track.stableKey]

    fun refreshVisibleSongs(current: List<SongItem>) {
        val queue = projectedState ?: return
        if (current.size != queue.entries.size || current.indices.any {
                LanPlaybackBinding.track(current[it])?.stableKey != queue.entries[it].track.stableKey
            }) return
        songs = current
        byEntry = queue.entries.mapIndexed { index, entry -> entry.id to current[index] }.toMap()
    }

    fun accept(queue: LanQueueState, hosting: Boolean, fallback: (ListenTogetherTrack) -> SongItem): List<SongItem> {
        val previous = byEntry
        val offered = if (hosting) offeredSources.groupBy { LanPlaybackBinding.track(it) }
            .mapValues { ArrayDeque(it.value) } else emptyMap()
        val consumed = IdentityHashMap<SongItem, Boolean>()
        val confirmedSongs = queue.entries.map { entry ->
            val offeredSong = offered[entry.track]?.removeFirstOrNull()?.also { consumed[it] = true }
            offeredSong
                ?: previous[entry.id]?.takeIf { LanPlaybackBinding.track(it)?.stableKey == entry.track.stableKey }
                ?: (if (hosting) source(entry.track) else null)
                ?: fallback(entry.track)
        }
        offeredSources = offeredSources.filterNot(consumed::containsKey)
        byEntry = queue.entries.mapIndexed { index, entry -> entry.id to confirmedSongs[index] }.toMap()
        state = queue
        updateProjection()
        return songs
    }

    fun currentIndex(): Int = projectedState?.let { queue -> queue.entries.indexOfFirst { it.id == queue.currentId } } ?: -1

    fun occurrenceId(index: Int, song: SongItem): String? {
        if (!LanPlaybackBinding.active) return null
        val entry = projectedState?.entries?.getOrNull(index) ?: return null
        return entry.id.takeIf { byEntry[entry.id] === song || LanPlaybackBinding.track(song)?.stableKey == entry.track.stableKey }
    }

    fun queueEditResult(result: LanQueueEditResult) {
        if (result.code != null) NPLogger.w(TAG, "stage=edit rejected by host code=${result.code} revision=${result.revision}")
        pendingMoves.complete(result.requestId, result.revision, result.code)
        publishProjection()
    }

    fun clearPendingMoves() {
        if (pendingMoves.clear()) publishProjection()
    }

    private fun updateProjection() {
        val confirmed = state ?: return
        val projected = pendingMoves.project(confirmed)
        projectedState = projected
        songs = projected.entries.map { byEntry.getValue(it.id) }
    }

    private fun publishProjection() {
        updateProjection()
        if (state != null) onProjectionChanged?.invoke(songs, currentIndex())
    }

    fun withSharedCover(song: SongItem, path: String?): SongItem = song.copy(customCoverUrl = path)

    private fun consume(source: PlaybackCommandSource, allowEmptyQueue: Boolean = false,
        edit: (LanQueueState) -> LanQueueEdit?): Boolean {
        if (source != PlaybackCommandSource.LOCAL || !LanPlaybackBinding.active) return false
        val queue = projectedState ?: if (allowEmptyQueue) LanQueueState() else return true
        val command = edit(queue) ?: run {
            NPLogger.w(TAG, "stage=edit dropped: nothing to share, queue=${queue.entries.size}")
            return true
        }
        NPLogger.d(TAG, "stage=edit type=${command.type} placement=${command.placement} tracks=${command.tracks.size} revision=${queue.revision}")
        onCommand?.invoke(command.copy(baseRevision = queue.revision))
        return true
    }

    fun move(from: Int, to: Int): Boolean {
        if (!LanPlaybackBinding.active) return false
        val queue = projectedState ?: return true
        val target = queue.entries.getOrNull(from) ?: return true
        val anchor = queue.entries.getOrNull(to) ?: return true
        if (from != to) moveEntry(target.id,
            anchor.id.takeUnless { to == 0 || to == queue.entries.lastIndex },
            when (to) { 0 -> "prepend"; queue.entries.lastIndex -> "end"; else -> if (from < to) "after" else "before" })
        return true
    }

    fun moveEntry(targetId: String, anchorId: String?, placement: String): Boolean {
        if (!LanPlaybackBinding.active) return false
        val queue = projectedState ?: return false
        if (queue.entries.none { it.id == targetId }) return false
        if (placement !in setOf("prepend", "end", "before", "after")) return false
        if (placement in setOf("before", "after") &&
            (anchorId == targetId || queue.entries.none { it.id == anchorId })) return false
        return stageOrderEdit(LanQueueEdit("MOVE", targetId = targetId,
            anchorId = anchorId.takeUnless { placement == "prepend" || placement == "end" }, placement = placement))
    }

    /**
     * 同一首歌在房间里有好几份时按编号挪用户点的那一份。只有一份时返回 false，照常交给主控决定位置
     *
     * [current] 是界面上的队列，确定要挪才拿来换掉手上的旧内容：逐首对照很长的队列会卡住点击
     */
    fun moveCopy(row: Int, song: SongItem, placement: QueueInsertPlacement, current: List<SongItem>): Boolean {
        val queue = projectedState ?: return false
        val target = repeatedEntry(row, song, queue) ?: return false
        if (placement == QueueInsertPlacement.NEXT && target == queue.currentId) return true
        refreshVisibleSongs(current)
        // 旧版主控的 INSERT 只认第一份，只能按编号挪到这台设备看到的当前歌曲后面。恰好在这时切歌会排在新的那首前面，再点一次就好
        return if (placement == QueueInsertPlacement.END) moveEntry(target, null, "end") else moveEntry(target, queue.currentId, "after")
    }

    private fun repeatedEntry(row: Int, song: SongItem, queue: LanQueueState): String? = occurrenceId(row, song)?.takeIf {
        val key = queue.entries[row].track.stableKey
        queue.entries.count { it.track.stableKey == key } > 1
    }

    private fun stageOrderEdit(edit: LanQueueEdit): Boolean {
        val dispatch = onCommand ?: return false
        val confirmed = state ?: return false
        val request = edit.copy(baseRevision = confirmed.revision, requestId = UUID.randomUUID().toString())
        if (!pendingMoves.stage(request, checkNotNull(request.requestId))) return false
        publishProjection()
        dispatch(request)
        return true
    }

    fun remove(indices: Set<Int>): Boolean = consume(PlaybackCommandSource.LOCAL) { queue ->
        val ids = indices.sorted().mapNotNull { queue.entries.getOrNull(it)?.id }
        if (ids.isEmpty()) null else LanQueueEdit("REMOVE", ids = ids)
    }

    fun insert(song: SongItem, placement: String): Boolean = consume(PlaybackCommandSource.LOCAL) {
        remember(listOf(song))
        track(song)?.let { LanQueueEdit("INSERT", tracks = listOf(it), placement = placement) }
    }

    /** 一次放进很多首歌，正在播放的歌留在原处。不在房间里时返回 null */
    fun insertAll(requested: List<SongItem>, placement: String): QueueBatchResult? {
        if (!LanPlaybackBinding.active) return null
        val queue = projectedState ?: return QueueBatchResult(0, refusedByRoom = requested.size)
        val offer = LanQueueBatch(requested, queue)
        if (offer.songs.isNotEmpty()) {
            remember(offer.songs)
            NPLogger.d(TAG, "stage=edit type=INSERT placement=$placement tracks=${offer.songs.size}/${requested.size} " +
                "batch=${queue.acceptsBatch} revision=${queue.revision}")
            offer.edits(placement).forEach { onCommand?.invoke(it) }
        }
        return QueueBatchResult(offer.songs.size, requested.size - offer.songs.size)
    }

    fun replaceCurrent(song: SongItem, source: PlaybackCommandSource): Boolean = consume(source) {
        remember(listOf(song))
        track(song)?.let { LanQueueEdit("REPLACE_CURRENT", tracks = listOf(it)) }
    }

    fun playlist(requested: List<SongItem>, index: Int, source: PlaybackCommandSource, fromCurrentQueue: Boolean): Boolean = consume(source, allowEmptyQueue = !fromCurrentQueue) { queue ->
        if (fromCurrentQueue) {
            queue.entries.getOrNull(index)?.let { LanQueueEdit("SELECT", targetId = it.id) }
        } else {
            val projection = LanQueueProjection.project(requested, index) ?: run {
                LanPlaybackBinding.command?.invoke("NEXT", null, 0.0)
                return@consume null
            }
            remember(requested)
            LanQueueEdit("REPLACE", tracks = projection.tracks, currentIndex = projection.selectedIndex)
        }
    }

    fun reorder(requested: List<SongItem>, currentIndex: Int, source: PlaybackCommandSource): Boolean {
        if (source != PlaybackCommandSource.LOCAL || !LanPlaybackBinding.active) return false
        val queue = projectedState ?: return false
        val order = matchingOrder(requested, currentIndex, queue) ?: return false
        if (order == queue.entries.map { it.id }) return true
        val target = singleMovedEntry(queue.entries.map { it.id }, order)
        if (target != null) {
            val to = order.indexOf(target)
            return moveEntry(target, order.getOrNull(to - 1),
                when (to) { 0 -> "prepend"; order.lastIndex -> "end"; else -> "after" })
        }
        return stageOrderEdit(LanQueueEdit("REORDER", ids = order))
    }

    private fun matchingOrder(requested: List<SongItem>, currentIndex: Int, queue: LanQueueState): List<String>? {
        if (requested.size != songs.size || requested.size != queue.entries.size) return null
        val available = songs.indices.toMutableSet()
        val order = arrayOfNulls<String>(songs.size)
        // 先保留提交的当前行，避免相同歌曲的两个 occurrence 在重排时互换身份
        val selected = this.currentIndex()
        if (selected >= 0 && currentIndex in requested.indices &&
            sameTrack(requested[currentIndex], songs[selected])) {
            order[currentIndex] = queue.entries[selected].id
            available.remove(selected)
        }
        for (index in requested.indices) {
            if (order[index] != null) continue
            val song = requested[index]
            val matched = available.firstOrNull { songs[it] === song }
                ?: available.firstOrNull { sameTrack(songs[it], song) }
                ?: return null
            available.remove(matched)
            order[index] = queue.entries[matched].id
        }
        return order.map { checkNotNull(it) }
    }

    private fun singleMovedEntry(before: List<String>, after: List<String>): String? {
        val first = before.indices.firstOrNull { before[it] != after[it] } ?: return null
        for (target in listOf(before[first], after[first])) {
            val candidate = before.toMutableList()
            candidate.remove(target)
            candidate.add(after.indexOf(target), target)
            if (candidate == after) return target
        }
        return null
    }

    fun cycleRepeat(source: PlaybackCommandSource): Boolean = consume(source) { queue ->
        LanQueueEdit("MODE", repeatMode = PlayerQueueNavigationOwner.nextRepeatMode(queue.repeatMode))
    }

    /** 本地只有上次回传的模式，在这里去重会吞掉紧跟着的撤回请求，是否重复交给主控判断 */
    fun repeat(mode: Int, source: PlaybackCommandSource): Boolean = consume(source) {
        LanQueueEdit("MODE", repeatMode = mode)
    }

    fun shuffle(enabled: Boolean, source: PlaybackCommandSource): Boolean = consume(source) {
        LanQueueEdit("MODE", shuffleEnabled = enabled)
    }

    /** 随机和循环一次提交，null 的不变 */
    fun modes(repeatMode: Int?, shuffleEnabled: Boolean?, source: PlaybackCommandSource): Boolean = consume(source) {
        LanQueueEdit("MODE", repeatMode = repeatMode, shuffleEnabled = shuffleEnabled)
    }

    /** 不在房间里时是 null */
    fun hasStep(forward: Boolean): Boolean? = projectedState?.hasStep(forward)

    fun step(direction: Int, force: Boolean, source: PlaybackCommandSource): Boolean = consume(source) {
        LanQueueEdit("STEP", placement = when { direction < 0 -> "previous"; force -> "next_force"; else -> "next" })
    }

    private fun track(song: SongItem): ListenTogetherTrack? = LanPlaybackBinding.track(song).also {
        if (it == null) LanPlaybackBinding.command?.invoke("NEXT", null, 0.0)
    }

    private fun sameTrack(first: SongItem, second: SongItem): Boolean {
        val key = LanPlaybackBinding.track(first)?.stableKey ?: return false
        return LanPlaybackBinding.track(second)?.stableKey == key
    }

    fun clear() {
        onCommand = null
        onProjectionChanged = null
        state = null
        projectedState = null
        pendingMoves.clear()
        songs = emptyList()
        byEntry = emptyMap()
        offeredSources = emptyList()
        hostSources.clear()
    }
}
