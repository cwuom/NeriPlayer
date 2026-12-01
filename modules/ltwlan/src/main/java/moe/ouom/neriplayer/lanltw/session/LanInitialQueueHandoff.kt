package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanQueueEdit

internal class LanInitialQueueHandoff<T : Any> {
    data class Acknowledged<T>(val initial: T? = null, val edit: LanQueueEdit? = null)

    private var initial: T? = null
    private var pending: LanQueueEdit? = null
    private var awaiting = false

    fun begin(playback: T) {
        initial = playback
        pending = null
        awaiting = true
    }

    fun offer(edit: LanQueueEdit): LanQueueEdit? {
        if (!awaiting) return edit
        pending = edit
        return null
    }

    fun acknowledge(revision: Long): Acknowledged<T> {
        val playback = initial
        val replacement = pending
        clear()
        return if (replacement == null) Acknowledged(initial = playback)
        else Acknowledged(edit = replacement.copy(baseRevision = revision))
    }

    fun reject(code: String): LanQueueEdit? {
        if (!awaiting) return null
        if (code == "STALE") {
            initial = null
            return null
        }
        val replacement = pending?.copy(baseRevision = 0)
        clear()
        return replacement
    }

    fun clear() {
        initial = null
        pending = null
        awaiting = false
    }
}
