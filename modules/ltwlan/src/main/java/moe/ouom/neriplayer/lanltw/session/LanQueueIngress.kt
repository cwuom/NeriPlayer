package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.protocol.LanQueueAssembler
import moe.ouom.neriplayer.lanltw.protocol.LanQueueReceipt

internal class LanQueueIngress(
    private val clock: LanClock,
    private val isMember: (String) -> Boolean,
    private val send: (String, LanMessage) -> Unit,
    private val dispatch: (String, LanMessage) -> Unit
) {
    private val transfers = LanQueueAssembler()

    fun receive(peer: String, message: LanMessage): Boolean {
        if (message.type != "LAN_QUEUE_CHUNK") return false
        if (isMember(peer)) receiveChunk(peer, message)
        return true
    }

    private fun receiveChunk(peer: String, message: LanMessage) {
        val chunk = message.queueChunk ?: return reject(peer, "INVALID")
        if (chunk.kind != "EDIT") return reject(peer, "DENIED")
        receiveTransfer(peer, transfers.accept(peer, chunk, clock.nowMs()))
    }

    private fun receiveTransfer(peer: String, receipt: LanQueueReceipt) {
        receipt.error?.let { reject(peer, it); return }
        receipt.ack?.let { send(peer, LanMessage("LAN_QUEUE_ACK", queueAck = it)) }
        receipt.message?.let { dispatch(peer, it) }
    }

    private fun reject(peer: String, code: String) { send(peer, LanMessage("LAN_ERROR", code = code)) }
    fun expire() { transfers.expire(clock.nowMs()) }
    fun remove(peer: String) { transfers.remove(peer) }
    fun clear() { transfers.clear() }
}
