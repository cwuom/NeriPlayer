package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import moe.ouom.neriplayer.lanltw.protocol.LanQueueAssembler
import moe.ouom.neriplayer.lanltw.protocol.LanQueueTransfer
import org.junit.Assert.*
import org.junit.Test

class LanQueueControlAdmissionTest {
    @Test fun armedPlaybackCommitDoesNotWaitForAnUnrelatedSnapshotTail() {
        val sent = mutableListOf<LanMessage>()
        lateinit var room: LanRoomEngine
        room = LanRoomEngine("r", "Room", LanClock { 1000.0 }) { _, message ->
            sent += LanQueueControlAdmission.reference(message, room.snapshot().queue)
        }
        room.join("host", "Host", true)
        room.join("member", "Member", false)
        val tracks = (1..2000).map { id -> ListenTogetherTrack("netease:$id", "netease", "$id",
            name = "歌曲".repeat(16) + id, artist = "Artist") }
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = tracks, currentIndex = 0)))
        var queue = requireNotNull(room.snapshot().queue)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("SELECT", queue.revision, targetId = queue.currentId)))
        queue = requireNotNull(room.snapshot().queue)
        val generation = room.snapshot().playback.revision
        val stream = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg")
        room.request("host", LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = generation, streamResource = stream))
        for (peer in listOf("host", "member")) room.request(peer,
            LanMessage("AUDIO_SOURCE_READY", loadGeneration = generation, mediaId = stream.mediaId))
        val arm = sent.last { it.type == "LAN_ARM_PLAYBACK" }
        assertEquals(LanQueueControlAdmission.Decision.APPLY, LanQueueControlAdmission.decide(arm, queue))
        room.request("host", LanMessage("LAN_OUTPUT_READY", revision = generation, loadGeneration = generation, mediaId = stream.mediaId))

        room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("MOVE", queue.revision,
            targetId = queue.entries.last().id, anchorId = queue.entries.first().id, placement = "before")))
        val updated = requireNotNull(room.snapshot().queue)
        assertTrue(updated.revision > queue.revision)
        val frames = LanQueueTransfer.frames(LanMessage("LAN_QUEUE_STATE", queueState = updated))
        assertTrue(frames.size > 1)
        val receiver = LanQueueAssembler()
        frames.dropLast(1).forEach { assertNull(receiver.accept("server", requireNotNull(it.queueChunk), 1000.0).message) }

        room.request("member", LanMessage("LAN_OUTPUT_READY", revision = generation, loadGeneration = generation, mediaId = stream.mediaId))
        val commit = sent.last { it.type == "SCHEDULED_ACTION" && it.scheduledAction?.type == "PLAY" }
        assertEquals(updated.revision, commit.queueRevision)
        assertEquals(generation, commit.revision)
        assertEquals(2000.0, requireNotNull(commit.serverTimeToExecute), 0.0)
        assertEquals(LanQueueControlAdmission.Decision.APPLY, LanQueueControlAdmission.decide(commit, queue))
        assertTrue(room.snapshot().playback.playing)
    }

    @Test fun anUnknownDuplicateOccurrenceWaitsForItsSnapshotAndOldSelectionsAreDiscarded() {
        val track = ListenTogetherTrack("netease:1", "netease", "1", name = "Song", artist = "Artist")
        val before = LanQueueState(1, listOf(LanQueueEntry("1", track)), "1")
        val selection = LanMessage("LAN_HOST_PLAY", queueRevision = 2, queueCurrentId = "2")
        assertEquals(LanQueueControlAdmission.Decision.WAIT, LanQueueControlAdmission.decide(selection, before))
        val current = before.copy(revision = 3, entries = listOf(LanQueueEntry("3", track)), currentId = "3")
        assertEquals(LanQueueControlAdmission.Decision.STALE, LanQueueControlAdmission.decide(selection, current))
    }
}
