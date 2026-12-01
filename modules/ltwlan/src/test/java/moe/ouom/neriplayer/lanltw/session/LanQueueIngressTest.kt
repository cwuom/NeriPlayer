package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.data.model.lan.LanQueueChunk
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import moe.ouom.neriplayer.lanltw.protocol.LanQueueTransfer
import org.junit.Assert.*
import org.junit.Test

class LanQueueIngressTest {
    @Test fun malformedChunksAndStateUploadsNeverReachTheRoomEngine() {
        val f = Fixture()
        val before = f.room.snapshot().queue
        assertTrue(f.ingress.receive("member", LanMessage("LAN_QUEUE_CHUNK")))
        assertEquals("INVALID", f.sent.last().second.code)
        f.ingress.receive("member", LanMessage("LAN_QUEUE_CHUNK", queueChunk = LanQueueChunk("x", "STATE", 0, 1, 1, "eA==")))
        assertEquals("DENIED", f.sent.last().second.code)
        f.ingress.receive("member", LanMessage("LAN_QUEUE_CHUNK", queueChunk = LanQueueChunk("x", "EDIT", 0, 65, 1, "eA==")))
        assertEquals("INVALID", f.sent.last().second.code)
        f.ingress.receive("member", LanMessage("LAN_QUEUE_CHUNK", queueChunk = LanQueueChunk("x", "EDIT", 0, 1, 1, "eA==")))
        assertEquals("INVALID", f.sent.last().second.code)
        assertTrue(f.submitted.isEmpty())
        assertEquals(before, f.room.snapshot().queue)
        assertFalse(f.sent.any { it.second.type == "LAN_QUEUE_ACK" })
    }

    @Test fun completeMemberEditIsAuthorizedAgainAfterTheLastChunkArrives() {
        val f = Fixture()
        val before = f.room.snapshot().queue
        val frames = f.replacementFrames()
        frames.dropLast(1).forEach { f.ingress.receive("member", it) }
        assertTrue(f.submitted.isEmpty())
        assertEquals(before, f.room.snapshot().queue)
        f.room.request("host", LanMessage("LAN_PERMISSIONS", permissions = LanPermissions(seek = false)))
        f.ingress.receive("member", frames.last())
        assertEquals(1, f.submitted.size)
        assertEquals("LAN_QUEUE_EDIT", f.submitted.single().second.type)
        assertEquals(before, f.room.snapshot().queue)
        assertTrue(f.sent.any { it.first == "member" && it.second.code == "DENIED" })
        assertEquals(frames.size, f.sent.count { it.first == "member" && it.second.type == "LAN_QUEUE_ACK" })
    }

    @Test fun chunksRemainIsolatedPerPeerAndDuplicateAcknowledgementsDoNotReplayAnEdit() {
        val f = Fixture()
        val before = requireNotNull(f.room.snapshot().queue)
        val frames = f.replacementFrames()
        frames.dropLast(1).forEach { f.ingress.receive("member", it) }
        f.ingress.receive("other", frames.last())
        f.ingress.receive("member", frames.first())
        assertTrue(f.submitted.isEmpty())
        assertEquals(before, f.room.snapshot().queue)
        f.ingress.receive("member", frames.last())
        assertEquals(1, f.submitted.size)
        assertEquals("member", f.submitted.single().first)
        assertEquals(2000, f.room.snapshot().queue?.entries?.size)
        assertEquals(before.revision + 1, f.room.snapshot().queue?.revision)
        f.ingress.receive("member", frames.last())
        assertEquals(1, f.submitted.size)
        assertEquals(frames.size + 2, f.sent.count { it.first == "member" && it.second.type == "LAN_QUEUE_ACK" })
        assertTrue(f.submitted.all { it.second.queueChunk == null && it.second.queueAck == null })
    }

    @Test fun unregisteredPeersCannotContributeChunksToARegisteredPeersTransaction() {
        val f = Fixture()
        val frames = f.replacementFrames()
        f.ingress.receive("unknown", frames.first())
        assertTrue(f.sent.none { it.first == "unknown" })
        frames.drop(1).forEach { f.ingress.receive("member", it) }
        assertTrue(f.submitted.isEmpty())
        f.ingress.receive("member", frames.first())
        assertEquals(1, f.submitted.size)
    }

    @Test fun leavingAndSessionCleanupDiscardIncompleteTransactions() {
        val f = Fixture()
        val before = f.room.snapshot().queue
        val frames = f.replacementFrames()
        f.ingress.receive("member", frames.first())
        f.ingress.remove("member")
        f.room.leave("member")
        f.room.join("member", "Rejoined member", false)
        frames.drop(1).forEach { f.ingress.receive("member", it) }
        assertTrue(f.submitted.isEmpty())
        assertEquals(before, f.room.snapshot().queue)
        f.ingress.clear()
        f.ingress.receive("member", frames.first())
        assertTrue(f.submitted.isEmpty())
    }

    @Test fun sessionTickExpiryReturnsAnExplicitErrorWithoutAcknowledgingLateChunks() {
        val f = Fixture()
        val frames = f.replacementFrames()
        f.ingress.receive("member", frames.first())
        f.now = 15_001.0
        f.ingress.expire()
        val acknowledgements = f.sent.count { it.second.type == "LAN_QUEUE_ACK" }
        f.ingress.receive("member", frames.last())
        assertEquals("QUEUE_TIMEOUT", f.sent.last().second.code)
        assertEquals(acknowledgements, f.sent.count { it.second.type == "LAN_QUEUE_ACK" })
        assertTrue(f.submitted.isEmpty())
    }

    @Test fun ordinaryControlMessagesRemainOwnedByTheEngine() {
        val f = Fixture()
        val message = LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("MODE", repeatMode = 2))
        assertFalse(f.ingress.receive("member", message))
        assertTrue(f.sent.isEmpty())
        assertTrue(f.submitted.isEmpty())
    }

    private class Fixture {
        var now = 0.0
        private val clock = LanClock { now }
        val sent = mutableListOf<Pair<String, LanMessage>>()
        val submitted = mutableListOf<Pair<String, LanMessage>>()
        val room = LanRoomEngine("r", "Room", clock) { peer, message -> sent += peer to message }
        val ingress = LanQueueIngress(clock,
            isMember = { peer -> room.snapshot().members.any { it.id == peer } },
            send = { peer, message -> sent += peer to message },
            dispatch = { peer, message -> submitted += peer to message; room.request(peer, message) })
        init {
            room.join("host", "Host", true)
            room.join("member", "Member", false)
            room.join("other", "Other", false)
            room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track(1), track(2)))))
            sent.clear()
        }
        fun replacementFrames(): List<LanMessage> {
            val tracks = (1..2000).map(::track)
            return LanQueueTransfer.frames(LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE",
                baseRevision = requireNotNull(room.snapshot().queue).revision, tracks = tracks, currentIndex = 0)))
                .also { assertTrue(it.size > 1) }
        }
        private fun track(id: Int) = ListenTogetherTrack("netease:$id", "netease", "$id",
            name = "歌曲".repeat(16) + id, artist = "Artist", durationMs = 120_000)
    }
}
