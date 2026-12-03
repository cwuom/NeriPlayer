package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test

class LanSourceDiagnosticsTest {
    @Test fun aRejectedQueueSourceCarriesItsIntentWithoutChangingTheCurrentPlayback() {
        val sent = mutableListOf<Pair<String, LanMessage>>()
        val room = LanRoomEngine("room", "room", LanClock { 0.0 }) { id, message -> sent += id to message }
        room.join("host", "host", true)
        room.join("member", "member", false)
        val track = ListenTogetherTrack("netease:1", "netease", "1", name = "Song", artist = "Test")
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track))))
        val before = room.snapshot()
        sent.clear()

        val privateTrack = ListenTogetherTrack("local:private", "local", "private", name = "Local song", artist = "Test")
        room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INSERT",
            tracks = listOf(privateTrack), baseRevision = requireNotNull(before.queue).revision)))

        val queueError = sent.single { it.second.type == "LAN_ERROR" }
        assertEquals("member", queueError.first)
        assertEquals("SOURCE", queueError.second.code)
        assertEquals("QUEUE_EDIT", queueError.second.intent)
        assertEquals(before.queue, room.snapshot().queue)
        assertEquals(before.playback, room.snapshot().playback)

        sent.clear()
        room.request("member", LanMessage("PLAY", intent = "NEXT", track = privateTrack))
        val playbackError = sent.single { it.second.type == "LAN_ERROR" }.second
        assertEquals("SOURCE", playbackError.code)
        assertNull(playbackError.intent)
    }

    @Test fun metadataAndSelectionFailuresReportOnlyTheirStageAndRevision() {
        val diagnostics = mutableListOf<String>()
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("room", "Private room name", LanClock { 0.0 },
            diagnostic = { diagnostics += it }) { _, message -> sent += message }
        room.join("host", "Private host name", true)
        room.join("member", "Private member name", false)
        val track = ListenTogetherTrack("netease:123", "netease", "123", name = "Private song name",
            artist = "Private artist name", durationMs = 120_000)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL",
            tracks = listOf(track.copy(name = track.name.repeat(50))))))
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track))))
        room.request("member", LanMessage("PLAY", intent = "NEXT", track = track.copy(stableKey = "netease:456", audioId = "456")))
        assertEquals(listOf("stage=queue-validation code=SOURCE revision=0 reason=metadata index=0 tracks=1",
            "stage=track-selection code=SOURCE revision=0"), diagnostics)
        assertTrue(sent.any { it.type == "LAN_ERROR" && it.code == "SOURCE" })
        assertTrue(diagnostics.none { it.contains("Private") || it.contains(track.stableKey) || it.contains("http") })
    }

    @Test fun aBadNonCurrentEntryReportsItsCategoryWithoutLeakingItsMetadata() {
        val diagnostics = mutableListOf<String>()
        val room = LanRoomEngine("room", "room", LanClock { 0.0 }, diagnostic = { diagnostics += it }) { _, _ -> }
        room.join("host", "host", true)
        val valid = ListenTogetherTrack("netease:1", "netease", "1", name = "Private song", artist = "Artist")
        for ((reason, bad) in listOf(
            "artist-length" to valid.copy(artist = "Private artist".repeat(60)),
            "album-length" to valid.copy(album = "Private album".repeat(60)),
            "identity" to valid.copy(stableKey = "netease:2")
        )) {
            room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL",
                tracks = listOf(valid, bad), currentIndex = 0)))
            assertEquals("stage=queue-validation code=SOURCE revision=0 reason=$reason index=1 tracks=2", diagnostics.last())
            assertNull(room.snapshot().queue)
        }
        assertTrue(diagnostics.none { it.contains("Private") || it.contains("netease:") })
    }
}
