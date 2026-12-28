package moe.ouom.neriplayer.lanltw.protocol

import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.data.model.lan.LanMessage

object LanCodec {
    const val MAX_BYTES = 64 * 1024
    private val queueRequestId = Regex("[A-Za-z0-9_-]{1,64}")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    fun encode(message: LanMessage): String = json.encodeToString(LanMessage.serializer(), message)
    internal fun size(message: LanMessage): Int = encode(message).toByteArray(Charsets.UTF_8).size
    fun decode(text: String): LanMessage? {
        if (text.length > MAX_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        return decoded(text)
    }
    internal fun decodeQueuePayload(text: String): LanMessage? {
        if (text.toByteArray(Charsets.UTF_8).size > LanQueueTransfer.MAX_BYTES) return null
        return decoded(text)?.takeIf { it.type in setOf("LAN_QUEUE_EDIT", "LAN_QUEUE_STATE") }
    }
    private fun decoded(text: String): LanMessage? =
        runCatching { json.decodeFromString(LanMessage.serializer(), text) }.getOrNull()?.takeIf { finite(it) && validQueue(it) }
    private fun validQueue(message: LanMessage): Boolean {
        if (!validQueueResult(message)) return false
        if (message.queueChunk?.let(LanQueueTransfer::validChunk) == false || message.queueAck?.let(LanQueueTransfer::validAck) == false) return false
        val state = message.queueState
        if (state != null && (state.revision < 0 || state.entries.size > LanQueueTransfer.MAX_ENTRIES || state.repeatMode !in 0..2 ||
                state.entries.any { !validEntryId(it.id) } || state.entries.map { it.id }.toSet().size != state.entries.size ||
                (if (state.entries.isEmpty()) state.currentId != null else state.entries.none { it.id == state.currentId }))) return false
        val edit = message.queueEdit ?: return true
        return edit.type.length in 1..32 && edit.baseRevision >= 0 && edit.tracks.size <= LanQueueTransfer.MAX_ENTRIES &&
            edit.ids.size <= LanQueueTransfer.MAX_ENTRIES && edit.ids.all(::validEntryId) &&
            edit.targetId?.let(::validEntryId) != false && edit.anchorId?.let(::validEntryId) != false &&
            edit.requestId?.let(::validQueueRequestId) != false
    }
    private fun validQueueResult(message: LanMessage): Boolean {
        val result = message.queueEditResult ?: return message.type != "LAN_QUEUE_EDIT_RESULT"
        return validQueueRequestId(result.requestId) && result.revision >= 0 &&
            result.code?.let { it.length in 1..64 } != false
    }
    fun validQueueRequestId(id: String): Boolean = queueRequestId.matches(id)
    private fun validEntryId(id: String) = id.length in 1..13 && id.all { it in '0'..'9' || it in 'a'..'z' }
    private fun finite(m: LanMessage): Boolean {
        val numbers = listOf(m.t0, m.t1, m.t2, m.clientRTT, m.clientCompensationMs, m.clientNudgeMs,
            m.trackTimeSeconds, m.serverTimeToExecute, m.bufferedUntilSeconds)
        return numbers.all { it == null || it.isFinite() } && (m.volume?.isFinite() != false)
    }
    fun validProbe(m: LanMessage): Boolean = m.t0 != null && m.probeGroupId != null && m.probeGroupIndex in 0..1
}
