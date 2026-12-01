package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult

internal class LanInitialQueueHandoff<T : Any> {
    data class Acknowledged<T>(val initial: T? = null, val edit: LanQueueEdit? = null)

    private var initial: T? = null
    private var upload: LanQueueEdit? = null
    private var result: LanQueueEditResult? = null
    private var pending: LanQueueEdit? = null
    private var startSent = false
    val unconfirmedUpload: LanQueueEdit? get() = upload.takeIf { result == null }

    fun begin(playback: T, edit: LanQueueEdit?) {
        clear()
        initial = playback
        upload = edit
    }

    fun offer(edit: LanQueueEdit): LanQueueEdit? {
        if (upload == null) return edit
        pending = edit
        return null
    }

    fun acknowledge(reply: LanQueueEditResult): Boolean {
        if (reply.requestId != upload?.requestId) return false
        if (result == null) {
            result = reply
            if (reply.code != null) initial = null
        }
        return true
    }

    fun takeReady(revision: Long): Acknowledged<T> {
        if (upload != null) {
            val reply = result ?: return Acknowledged()
            if (revision < reply.revision) return Acknowledged()
            upload = null
            result = null
        }
        pending?.let { replacement ->
            clear()
            return Acknowledged(edit = replacement.copy(baseRevision = revision))
        }
        if (startSent) return Acknowledged()
        val playback = initial ?: return Acknowledged()
        startSent = true
        return Acknowledged(initial = playback)
    }

    fun playbackObserved() { initial = null }

    fun connectionLost() { startSent = false }

    fun clear() {
        initial = null
        upload = null
        result = null
        pending = null
        startSent = false
    }
}
