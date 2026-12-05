package moe.ouom.neriplayer.lanltw.protocol

import java.util.Base64
import java.util.UUID
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueAck
import moe.ouom.neriplayer.data.model.lan.LanQueueChunk
import moe.ouom.neriplayer.data.model.lan.LanQueueState

internal object LanQueueTransfer {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val CHUNK_BYTES = 32 * 1024
    const val MAX_CHUNKS = 64
    const val MAX_ENTRIES = 2_000
    private val transferId = Regex("[A-Za-z0-9-]{1,64}")

    fun frames(message: LanMessage): List<LanMessage> {
        require(message.type in setOf("LAN_QUEUE_EDIT", "LAN_QUEUE_STATE"))
        val bytes = checkedPayload(message)
        if (bytes.size <= LanCodec.MAX_BYTES) return listOf(message)
        val id = UUID.randomUUID().toString()
        val count = (bytes.size + CHUNK_BYTES - 1) / CHUNK_BYTES
        val kind = if (message.type == "LAN_QUEUE_EDIT") "EDIT" else "STATE"
        return (0 until count).map { index ->
            val start = index * CHUNK_BYTES
            val data = Base64.getEncoder().encodeToString(bytes.copyOfRange(start, minOf(start + CHUNK_BYTES, bytes.size)))
            LanMessage("LAN_QUEUE_CHUNK", queueChunk = LanQueueChunk(id, kind, index, count, bytes.size, data))
        }
    }

    fun validateInitial(queue: LanQueueState) {
        require(queue.entries.size <= MAX_ENTRIES) { "QUEUE_LIMIT" }
        val index = queue.entries.indexOfFirst { it.id == queue.currentId }
        val entries = queue.entries.mapIndexed { offset, entry -> entry.copy(id = (offset + 1).toString(36)) }
        checkedPayload(LanMessage("LAN_QUEUE_STATE", queueState = queue.copy(revision = 1,
            entries = entries, currentId = entries.getOrNull(index)?.id)))
    }

    private fun checkedPayload(message: LanMessage): ByteArray {
        require((message.queueState?.entries?.size ?: 0) <= MAX_ENTRIES &&
            (message.queueEdit?.tracks?.size ?: 0) <= MAX_ENTRIES &&
            (message.queueEdit?.ids?.size ?: 0) <= MAX_ENTRIES) { "QUEUE_LIMIT" }
        return LanCodec.encode(message).toByteArray(Charsets.UTF_8).also {
            require(it.size <= MAX_BYTES) { "QUEUE_LIMIT" }
        }
    }

    fun validChunk(chunk: LanQueueChunk): Boolean {
        if (!transferId.matches(chunk.transferId) || chunk.kind !in setOf("EDIT", "STATE") ||
            chunk.byteLength !in 1..MAX_BYTES || chunk.count !in 1..MAX_CHUNKS || chunk.index !in 0 until chunk.count ||
            chunk.count != (chunk.byteLength + CHUNK_BYTES - 1) / CHUNK_BYTES || chunk.data.length > 4 * ((CHUNK_BYTES + 2) / 3)) return false
        val expected = minOf(CHUNK_BYTES, chunk.byteLength - chunk.index * CHUNK_BYTES)
        return runCatching { Base64.getDecoder().decode(chunk.data).size == expected }.getOrDefault(false)
    }

    fun validAck(ack: LanQueueAck): Boolean = transferId.matches(ack.transferId) && ack.index in 0 until MAX_CHUNKS
}

internal data class LanQueueReceipt(val ack: LanQueueAck? = null, val message: LanMessage? = null, val error: String? = null)

internal class LanQueueAssembler {
    private data class Pending(val header: LanQueueChunk, var lastNewChunkAt: Double,
        val parts: Array<ByteArray?> = arrayOfNulls(header.count), var received: Int = 0)
    private data class Completed(val id: String, val at: Double)
    private val pending = mutableMapOf<String, Pending>()
    private val completed = mutableMapOf<String, Completed>()
    private val expired = mutableMapOf<String, Completed>()

    fun accept(peer: String, chunk: LanQueueChunk, now: Double): LanQueueReceipt {
        expire(now)
        if (!LanQueueTransfer.validChunk(chunk)) return LanQueueReceipt(error = "INVALID")
        if (expired[peer]?.id == chunk.transferId) return LanQueueReceipt(error = "QUEUE_TIMEOUT")
        val ack = LanQueueAck(chunk.transferId, chunk.index)
        if (completed[peer]?.id == chunk.transferId) return LanQueueReceipt(ack)
        val transaction = pending[peer] ?: Pending(chunk, now).also { pending[peer] = it }
        if (!sameTransfer(transaction.header, chunk)) {
            pending.remove(peer)
            return LanQueueReceipt(error = "INVALID")
        }
        val bytes = Base64.getDecoder().decode(chunk.data)
        val existing = transaction.parts[chunk.index]
        if (existing != null && !existing.contentEquals(bytes)) {
            pending.remove(peer)
            return LanQueueReceipt(error = "INVALID")
        }
        if (existing == null) {
            transaction.parts[chunk.index] = bytes
            transaction.received++
            transaction.lastNewChunkAt = now
        }
        if (transaction.received != chunk.count) return LanQueueReceipt(ack)
        pending.remove(peer)
        val payload = ByteArray(chunk.byteLength)
        transaction.parts.forEachIndexed { index, part -> checkNotNull(part).copyInto(payload, index * LanQueueTransfer.CHUNK_BYTES) }
        val message = LanCodec.decodeQueuePayload(payload.toString(Charsets.UTF_8))
        val expected = if (chunk.kind == "EDIT") "LAN_QUEUE_EDIT" else "LAN_QUEUE_STATE"
        if (message?.type != expected || message.queueChunk != null || message.queueAck != null) return LanQueueReceipt(error = "INVALID")
        completed[peer] = Completed(chunk.transferId, now)
        return LanQueueReceipt(ack, message)
    }

    private fun sameTransfer(first: LanQueueChunk, next: LanQueueChunk) = first.transferId == next.transferId &&
        first.kind == next.kind && first.count == next.count && first.byteLength == next.byteLength

    fun expire(now: Double) {
        val timedOut = pending.filterValues { now - it.lastNewChunkAt >= 15_000.0 }
        timedOut.forEach { (peer, transaction) ->
            expired[peer] = Completed(transaction.header.transferId, now)
            pending.remove(peer)
        }
        completed.entries.removeAll { now - it.value.at >= 15_000.0 }
        expired.entries.removeAll { now - it.value.at >= 15_000.0 }
    }
    fun remove(peer: String) { pending.remove(peer); completed.remove(peer); expired.remove(peer) }
    fun clear() { pending.clear(); completed.clear(); expired.clear() }
}
