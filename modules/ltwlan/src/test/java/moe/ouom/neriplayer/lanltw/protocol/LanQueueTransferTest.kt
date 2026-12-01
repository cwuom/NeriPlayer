package moe.ouom.neriplayer.lanltw.protocol

import java.util.Base64
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test

class LanQueueTransferTest {
    @Test fun twoThousandTracksTravelWithinFrameLimitsAndCommitOnlyWhenComplete() {
        val message = largeState()
        val frames = LanQueueTransfer.frames(message)
        assertTrue(frames.size in 2..64)
        assertTrue(frames.all { LanCodec.encode(it).toByteArray(Charsets.UTF_8).size <= LanCodec.MAX_BYTES })
        val receiver = LanQueueAssembler()
        for (frame in frames.dropLast(1)) {
            val receipt = receiver.accept("server", requireNotNull(frame.queueChunk), 0.0)
            assertNotNull(receipt.ack)
            assertNull(receipt.message)
            assertNull(receipt.error)
        }
        val last = requireNotNull(frames.last().queueChunk)
        assertEquals(message, receiver.accept("server", last, 1.0).message)
        assertNull(receiver.accept("server", last, 2.0).message)
    }

    @Test fun outOfOrderChunksAndIdenticalDuplicatesAreSafe() {
        val frames = LanQueueTransfer.frames(largeState())
        val receiver = LanQueueAssembler()
        val first = requireNotNull(frames.last().queueChunk)
        assertNull(receiver.accept("peer", first, 0.0).message)
        assertNull(receiver.accept("peer", first, 1.0).message)
        var received: LanMessage? = null
        for (frame in frames.dropLast(1).reversed()) {
            receiver.accept("peer", requireNotNull(frame.queueChunk), 2.0).message?.let { received = it }
        }
        assertEquals(largeState(), received)
    }

    @Test fun membersCannotSharePartialTransactionsAndConflictingDuplicatesAbort() {
        val frames = LanQueueTransfer.frames(largeState())
        val first = requireNotNull(frames.first().queueChunk)
        val receiver = LanQueueAssembler()
        assertNull(receiver.accept("a", first, 0.0).message)
        for (frame in frames.drop(1)) assertNull(receiver.accept("b", requireNotNull(frame.queueChunk), 1.0).message)
        val bytes = Base64.getDecoder().decode(first.data).also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertEquals("INVALID", receiver.accept("a", first.copy(data = Base64.getEncoder().encodeToString(bytes)), 2.0).error)
        for (frame in frames.drop(1)) assertNull(receiver.accept("a", requireNotNull(frame.queueChunk), 3.0).message)
    }

    @Test fun expiredPartialTransferCannotCommitFromOnlyItsRemainingChunks() {
        val frames = LanQueueTransfer.frames(largeState())
        val receiver = LanQueueAssembler()
        receiver.accept("peer", requireNotNull(frames.first().queueChunk), 0.0)
        receiver.expire(15_001.0)
        for (frame in frames.drop(1)) {
            val received = receiver.accept("peer", requireNotNull(frame.queueChunk), 15_002.0)
            assertNull(received.message)
            assertEquals("QUEUE_TIMEOUT", received.error)
            assertNull(received.ack)
        }
    }

    @Test fun progressingTransferCanTakeLongerThanTheIdleTimeout() {
        val message = largeState()
        val frames = LanQueueTransfer.frames(message)
        assertTrue(frames.size > 16)
        val receiver = LanQueueAssembler()
        var received: LanMessage? = null
        for ((index, frame) in frames.withIndex()) {
            val result = receiver.accept("peer", requireNotNull(frame.queueChunk), index * 1_000.0)
            assertNull(result.error)
            result.message?.let { received = it }
        }
        assertEquals(message, received)
    }

    @Test fun duplicateChunksDoNotKeepAnIncompleteTransferAlive() {
        val first = requireNotNull(LanQueueTransfer.frames(largeState()).first().queueChunk)
        val receiver = LanQueueAssembler()
        receiver.accept("peer", first, 0.0)
        assertNotNull(receiver.accept("peer", first, 14_000.0).ack)
        val expired = receiver.accept("peer", first, 15_001.0)
        assertEquals("QUEUE_TIMEOUT", expired.error)
        assertNull(expired.ack)
    }

    @Test fun transactionByteLimitIsCheckedBeforeSplitting() {
        val track = ListenTogetherTrack("netease:1", "netease", "1", name = "中".repeat(LanQueueTransfer.MAX_BYTES), artist = "Artist")
        val message = LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", tracks = listOf(track)))
        val error = assertThrows(IllegalArgumentException::class.java) { LanQueueTransfer.frames(message) }
        assertEquals("QUEUE_LIMIT", error.message)
    }

    @Test fun trackCountIsCheckedBeforeStartingAChunkTransaction() {
        val track = ListenTogetherTrack("netease:1", "netease", "1", name = "Song", artist = "Artist")
        val edit = LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", tracks = List(2001) { track }))
        assertEquals("QUEUE_LIMIT", assertThrows(IllegalArgumentException::class.java) { LanQueueTransfer.frames(edit) }.message)
        val entries = List(2001) { index -> LanQueueEntry((index + 1).toString(36), track) }
        assertEquals("QUEUE_LIMIT", assertThrows(IllegalArgumentException::class.java) {
            LanQueueTransfer.validateInitial(LanQueueState(entries = entries, currentId = entries.first().id))
        }.message)
    }

    private fun largeState(): LanMessage {
        val entries = (1..2000).map { id ->
            LanQueueEntry(id.toString(36), ListenTogetherTrack("netease:$id", "netease", "$id",
                name = "歌曲".repeat(32) + id, artist = "Artist", durationMs = 120_000))
        }
        return LanMessage("LAN_QUEUE_STATE", queueState = LanQueueState(3, entries, entries[1000].id))
    }
}
