package moe.ouom.neriplayer.engine.lan

import java.util.UUID
import moe.ouom.neriplayer.core.player.lan.queue.LanQueuePendingMoves
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanQueueCapacity

/**
 * 房间队列在这台设备上的样子。
 *
 * 队列由房主说了算，这里只提要求。拖动排序先显示再等答复，不然手一松那一行会弹回去再跳过来
 */
class RoomQueue(private val send: (LanQueueEdit) -> Unit) {
    var confirmed: LanQueueState? = null
        private set
    var shown: LanQueueState? = null
        private set
    private val moves = LanQueuePendingMoves()

    /** 旧版房主一次只收一首；一口气加很多时排着队发，免得把连接塞满 */
    private val waiting = ArrayDeque<LanQueueEdit>()
    private val sending = HashSet<String>()

    val current: LanQueueEntry? get() = shown?.let { queue -> queue.entries.firstOrNull { it.id == queue.currentId } }

    /** 旧的一份返回 false */
    fun accept(queue: LanQueueState): Boolean {
        if (queue.revision <= (confirmed?.revision ?: -1)) return false
        confirmed = queue
        project()
        return true
    }

    /** 返回 true 表示显示的顺序可能变了 */
    fun finish(result: LanQueueEditResult): Boolean {
        if (sending.remove(result.requestId)) {
            // 一首被拒绝，后面的多半也一样，不再一首首去碰
            if (result.code == null) sendWaiting() else waiting.clear()
            return false
        }
        moves.complete(result.requestId, result.revision, result.code)
        project()
        return true
    }

    /** 断线后不知道哪些做成了，都不算数，等房间重新发队列 */
    fun forgetPending() {
        waiting.clear()
        sending.clear()
        moves.clear()
        project()
    }

    private fun project() { shown = confirmed?.let(moves::project) }

    private fun request(edit: LanQueueEdit) = send(edit.copy(baseRevision = shown?.revision ?: 0))

    // region 要求

    fun select(id: String) = request(LanQueueEdit("SELECT", targetId = id))

    /** 手动切歌到头总能绕回去，和自己听的时候一样 */
    fun step(direction: Int) {
        val queue = shown ?: return
        if (direction < 0 && queue.repeatMode == 0 && queue.entries.firstOrNull()?.id == queue.currentId) return queue.entries.lastOrNull()?.let { select(it.id) } ?: Unit
        request(LanQueueEdit("STEP", placement = if (direction < 0) "previous" else "next_force"))
    }

    fun replace(tracks: List<ListenTogetherTrack>, index: Int, shuffled: Boolean?) =
        request(LanQueueEdit("REPLACE", tracks = tracks, currentIndex = index, shuffleEnabled = shuffled))

    fun playNow(track: ListenTogetherTrack) = request(LanQueueEdit("REPLACE_CURRENT", tracks = listOf(track)))

    /** 返回房间放不下的有几首。正在放的留在原处，不用交 */
    fun insert(tracks: List<ListenTogetherTrack>, isNext: Boolean): Int {
        val room = shown ?: return tracks.size
        val wanted = tracks.distinctBy { it.stableKey }.filter { it.stableKey != current?.track?.stableKey }
        val fitting = LanQueueCapacity.fitting(room, wanted)
        val placement = if (isNext) "next" else "end"
        if (room.acceptsBatch) {
            if (fitting.isNotEmpty()) request(LanQueueEdit("INSERT", tracks = fitting, placement = placement))
            return wanted.size - fitting.size
        }
        // 每一首都插在当前歌后面，倒着来最后的先后才对
        for (track in if (isNext) fitting.asReversed() else fitting) {
            waiting += LanQueueEdit("INSERT", tracks = listOf(track), placement = placement, requestId = UUID.randomUUID().toString())
        }
        sendWaiting()
        return wanted.size - fitting.size
    }

    private fun sendWaiting() {
        while (sending.size < MAX_SENDING) {
            val next = waiting.removeFirstOrNull() ?: return
            sending += checkNotNull(next.requestId)
            request(next)
        }
    }

    fun remove(ids: Collection<String>) {
        if (ids.isNotEmpty()) request(LanQueueEdit("REMOVE", ids = ids.toList()))
    }

    fun setMode(repeat: Int? = null, shuffled: Boolean? = null) = request(LanQueueEdit("MODE", repeatMode = repeat, shuffleEnabled = shuffled))

    /** 把 [id] 挪到 [anchor] 的前面或后面 */
    fun move(id: String, anchor: String, isAfter: Boolean) =
        rearrange(LanQueueEdit("MOVE", targetId = id, anchorId = anchor, placement = if (isAfter) "after" else "before"))

    /**
     * 依次排到正在放的那首后面。
     *
     * 一首首说“放在谁后面”，房间的队列刚变过也做得成；整张新顺序只要队列变过就会被拒绝，挪得太多时才用
     */
    fun moveNext(ids: Collection<String>) {
        val queue = shown ?: return
        val picked = LinkedHashSet(ids) - setOfNotNull(queue.currentId)
        if (picked.size > MAX_SENDING) {
            val rest = queue.entries.map { it.id }.filter { it !in picked }
            val position = rest.indexOf(queue.currentId) + 1
            return reorder(rest.take(position) + picked + rest.drop(position))
        }
        var anchor = queue.currentId
        for (id in picked) {
            rearrange(LanQueueEdit("MOVE", targetId = id, anchorId = anchor, placement = if (anchor == null) "prepend" else "after"))
            anchor = id
        }
    }

    fun reorder(ids: List<String>) = rearrange(LanQueueEdit("REORDER", ids = ids))

    private fun rearrange(edit: LanQueueEdit) {
        val request = edit.copy(baseRevision = confirmed?.revision ?: return, requestId = UUID.randomUUID().toString())
        if (!moves.stage(request, checkNotNull(request.requestId))) return
        project()
        send(request)
    }

    // endregion

    private companion object { const val MAX_SENDING = 8 }
}
