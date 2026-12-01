package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueState

internal class LanQueuePendingMoves {
    private data class Pending(val id: String, val move: LanQueueEdit, var committedRevision: Long? = null)
    private val pending = mutableListOf<Pending>()
    val hasPending: Boolean get() = pending.isNotEmpty()

    fun stage(move: LanQueueEdit, requestId: String): Boolean {
        if (move.type !in setOf("MOVE", "REORDER") || pending.size >= MAX_PENDING || pending.any { it.id == requestId }) return false
        pending += Pending(requestId, move)
        return true
    }

    fun complete(requestId: String, revision: Long, code: String?) {
        val request = pending.firstOrNull { it.id == requestId } ?: return
        if (code == null) request.committedRevision = revision
        else pending.remove(request)
    }

    fun project(queue: LanQueueState): LanQueueState {
        // 业务确认可以先于分块快照到达，收到对应修订前仍保留本地移动
        pending.removeAll { it.committedRevision?.let { committed -> committed <= queue.revision } == true }
        return pending.fold(queue) { projected, request -> applyMove(projected, request.move) }
    }

    fun clear(): Boolean = pending.isNotEmpty().also { pending.clear() }

    private fun applyMove(queue: LanQueueState, move: LanQueueEdit): LanQueueState {
        if (move.type == "REORDER") {
            val byId = queue.entries.associateBy { it.id }
            if (move.ids.size != queue.entries.size || move.ids.toSet() != byId.keys) return queue
            return queue.copy(entries = move.ids.map(byId::getValue))
        }
        val selected = queue.entries.firstOrNull { it.id == move.targetId } ?: return queue
        val entries = queue.entries.filterNot { it.id == selected.id }.toMutableList()
        val destination = when (move.placement) {
            "prepend" -> 0
            "end" -> entries.size
            "before", "after" -> {
                val anchor = entries.indexOfFirst { it.id == move.anchorId }
                if (anchor < 0) return queue
                anchor + if (move.placement == "after") 1 else 0
            }
            else -> return queue
        }
        entries.add(destination, selected)
        return queue.copy(entries = entries)
    }

    private companion object { const val MAX_PENDING = 32 }
}
