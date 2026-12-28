package moe.ouom.neriplayer.lanltw.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueAck
import moe.ouom.neriplayer.lanltw.protocol.LanQueueTransfer

internal class LanQueueSender(scope: CoroutineScope, private val send: (LanMessage) -> Boolean,
    private val failure: (String) -> Unit) {
    private val pending = ArrayDeque<LanMessage>()
    private val available = Channel<Unit>(Channel.CONFLATED)
    private val acknowledgements = Channel<LanQueueAck>(32)
    private val worker = scope.launch {
        while (isActive) {
            available.receive()
            while (isActive && pending.isNotEmpty()) {
                val message = pending.removeFirst()
                val frames = try { withContext(Dispatchers.Default) { LanQueueTransfer.frames(message) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: IllegalArgumentException) {
                    NPLogger.w("LAN-Session", "stage=queue-encode-failed type=${message.type} entries=${message.queueState?.entries?.size ?: message.queueEdit?.tracks?.size}", error)
                    failure("QUEUE_LIMIT"); continue
                }
                if (!transmit(frames)) { failure("NETWORK"); return@launch }
            }
        }
    }

    fun offer(message: LanMessage): Boolean {
        if (!worker.isActive) return false
        if (message.type == "LAN_QUEUE_STATE") pending.removeAll { it.type == "LAN_QUEUE_STATE" }
        if (pending.size >= LanQueueTransfer.MAX_ENTRIES) return false
        pending.addLast(message)
        return available.trySend(Unit).isSuccess
    }

    fun acknowledge(ack: LanQueueAck) { acknowledgements.trySend(ack) }

    private suspend fun transmit(frames: List<LanMessage>): Boolean {
        for (frame in frames) {
            if (!send(frame)) return false
            val chunk = frame.queueChunk
            if (chunk == null) {
                // 主控一秒收到太多消息会断开连接。旧版主控只能一首一首地收歌，发很多首时要隔开
                if (frame.type == "LAN_QUEUE_EDIT") delay(EDIT_GAP_MS)
                continue
            }
            val acknowledged = withTimeoutOrNull(5000) {
                var matched = false
                while (!matched) {
                    val ack = acknowledgements.receive()
                    matched = ack.transferId == chunk.transferId && ack.index == chunk.index
                }
                true
            } ?: false
            if (!acknowledged) {
                NPLogger.w("LAN-Session", "stage=queue-ack-timeout kind=${chunk.kind} chunk=${chunk.index + 1}/${chunk.count}")
                return false
            }
            delay(EDIT_GAP_MS)
        }
        return true
    }

    private companion object { const val EDIT_GAP_MS = 25L }

    fun close() { worker.cancel(); pending.clear(); available.close(); acknowledgements.close() }
}
