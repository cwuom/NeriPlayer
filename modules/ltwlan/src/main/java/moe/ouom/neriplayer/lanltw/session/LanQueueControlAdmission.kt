package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueState

internal object LanQueueControlAdmission {
    enum class Decision { APPLY, WAIT, STALE }

    fun reference(message: LanMessage, queue: LanQueueState?): LanMessage =
        if (requiresQueue(message) && queue != null) message.copy(queueRevision = queue.revision, queueCurrentId = queue.currentId)
        else message

    fun decide(message: LanMessage, queue: LanQueueState?): Decision {
        val revision = message.queueRevision ?: return Decision.APPLY
        if (!requiresQueue(message)) return Decision.APPLY
        if (queue != null && queue.currentId == message.queueCurrentId && queue.entries.any { it.id == queue.currentId }) return Decision.APPLY
        if (queue == null || queue.revision < revision) return Decision.WAIT
        return Decision.STALE
    }

    private fun requiresQueue(message: LanMessage): Boolean =
        message.type in setOf("LAN_HOST_PLAY", "LAN_ARM_PLAYBACK", "SCHEDULED_ACTION", "LAN_PAUSED_STATE") ||
            (message.type == "ROOM_EVENT" && message.event?.type == "LOAD_AUDIO_SOURCE")
}
