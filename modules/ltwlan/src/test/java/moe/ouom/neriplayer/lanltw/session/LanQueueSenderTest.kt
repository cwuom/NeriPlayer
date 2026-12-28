package moe.ouom.neriplayer.lanltw.session

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueAck
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test

class LanQueueSenderTest {
    @Test fun oversizedQueueReportsItsLimitAndLeavesTheConnectionUsableForTheNextCommand() = runBlocking {
        val wire = Channel<LanMessage>(Channel.UNLIMITED)
        val failures = Channel<String>(Channel.UNLIMITED)
        val sender = LanQueueSender(this, { wire.trySend(it).isSuccess }, { failures.trySend(it) })
        try {
            val track = ListenTogetherTrack("netease:1", "netease", "1", name = "Song", artist = "Artist")
            sender.offer(LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", tracks = List(2001) { track })))
            assertEquals("QUEUE_LIMIT", withTimeout(5000) { failures.receive() })
            assertTrue(wire.tryReceive().isFailure)
            val next = LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("MODE", repeatMode = 2))
            assertTrue(sender.offer(next))
            assertEquals(next, withTimeout(5000) { wire.receive() })
        } finally { sender.close(); wire.close(); failures.close() }
    }

    @Test fun largeQueueUploadWaitsForEachAcknowledgementBeforeSendingTheNextChunk() = runBlocking {
        val wire = Channel<LanMessage>(Channel.UNLIMITED)
        val failures = mutableListOf<String>()
        val sentAt = mutableListOf<Long>()
        val sender = LanQueueSender(this, { sentAt += System.nanoTime(); wire.trySend(it).isSuccess }, { failures += it })
        try {
            val tracks = (1..2000).map { id -> ListenTogetherTrack("netease:$id", "netease", "$id",
                name = "歌曲".repeat(32) + id, artist = "Artist") }
            assertTrue(sender.offer(LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", tracks = tracks))))
            val first = withTimeout(5000) { wire.receive() }.queueChunk!!
            assertEquals(0, first.index)
            assertTrue(wire.tryReceive().isFailure)
            sender.acknowledge(LanQueueAck(first.transferId, first.index))
            for (index in 1 until first.count) {
                val chunk = withTimeout(5000) { wire.receive() }.queueChunk!!
                assertEquals(index, chunk.index)
                assertTrue(wire.tryReceive().isFailure)
                sender.acknowledge(LanQueueAck(chunk.transferId, chunk.index))
            }
            assertTrue(failures.isEmpty())
            assertTrue(sentAt.zipWithNext().all { (before, after) -> after - before >= 20_000_000L })
        } finally { sender.close(); wire.close() }
    }

    @Test fun manySingleSongEditsAllLeaveOneByOneBelowTheHostsMessageLimit() = runBlocking {
        val wire = Channel<LanMessage>(Channel.UNLIMITED)
        val failures = mutableListOf<String>()
        val sentAt = mutableListOf<Long>()
        val sender = LanQueueSender(this, { sentAt += System.nanoTime(); wire.trySend(it).isSuccess }, { failures += it })
        try {
            val edits = (1..60).map { id ->
                val track = ListenTogetherTrack("netease:$id", "netease", "$id", name = "Song $id", artist = "Artist")
                LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INSERT", tracks = listOf(track), placement = "end"))
            }
            assertTrue(edits.all(sender::offer))
            assertEquals(edits, edits.map { withTimeout(5000) { wire.receive() } })
            assertTrue(failures.isEmpty())
            assertTrue(sentAt.zipWithNext().all { (before, after) -> after - before >= 20_000_000L })
        } finally { sender.close(); wire.close() }
    }
}
