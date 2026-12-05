package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import org.junit.Assert.*
import org.junit.Test

class LanInitialQueueHandoffTest {
    private val upload = LanQueueEdit("INITIAL", tracks = listOf(track(1)), requestId = "initial")

    @Test fun aPlaylistSelectedBeforeTheInitialSnapshotUsesTheAcknowledgedRevision() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("room", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback", upload)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = upload))
        val initialQueue = requireNotNull(room.snapshot().queue)
        val replacement = LanQueueEdit("REPLACE", tracks = listOf(track(2)), currentIndex = 0)

        assertNull(handoff.offer(replacement))
        assertEquals("netease:1", room.snapshot().queue?.entries?.single()?.track?.stableKey)
        assertTrue(handoff.acknowledge(sent.single { it.type == "LAN_QUEUE_EDIT_RESULT" }.queueEditResult!!))
        val acknowledged = handoff.takeReady(initialQueue.revision)
        assertNull(acknowledged.initial)
        assertEquals(1L, acknowledged.edit?.baseRevision)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = requireNotNull(acknowledged.edit)))

        assertEquals("netease:2", room.snapshot().playback.track?.stableKey)
        assertFalse(sent.any { it.type == "LAN_ERROR" })
        assertTrue(sent.any { it.type == "LAN_HOST_PLAY" && it.track?.stableKey == "netease:2" })
    }

    @Test fun onlyTheLatestPlaylistIsSentAfterInitialAcknowledgement() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback", upload)
        val first = LanQueueEdit("REPLACE", tracks = listOf(track(2)))
        val latest = LanQueueEdit("REPLACE", tracks = listOf(track(3)), currentIndex = 0)

        assertNull(handoff.offer(first))
        assertNull(handoff.offer(latest))

        assertTrue(handoff.acknowledge(result(7)))
        val acknowledged = handoff.takeReady(7)
        assertNull(acknowledged.initial)
        assertEquals(latest.copy(baseRevision = 7), acknowledged.edit)
        assertNull(handoff.takeReady(8).edit)
    }

    @Test fun normalInitialAcknowledgementStartsTheOriginalPlaybackOnce() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("initial playback", upload)

        assertNull(handoff.takeReady(7).initial)
        assertFalse(handoff.acknowledge(LanQueueEditResult("another_edit", 7)))
        assertNull(handoff.takeReady(7).initial)
        assertTrue(handoff.acknowledge(result(1)))
        assertNull(handoff.takeReady(0).initial)

        val acknowledged = handoff.takeReady(1)

        assertEquals("initial playback", acknowledged.initial)
        assertNull(acknowledged.edit)
        assertNull(handoff.takeReady(1).initial)
    }

    @Test fun aRejectedInitialQueueReleasesTheLatestPlaylistAtRevisionZero() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback", upload)
        val replacement = LanQueueEdit("REPLACE", baseRevision = 15, tracks = listOf(track(2)))
        assertNull(handoff.offer(replacement))

        assertTrue(handoff.acknowledge(result(0, "SOURCE")))
        assertEquals(replacement.copy(baseRevision = 0), handoff.takeReady(0).edit)
        assertNull(handoff.takeReady(1).initial)
        assertFalse(handoff.acknowledge(result(0, "SOURCE")))
        assertSame(replacement, handoff.offer(replacement))
    }

    @Test fun leavingDropsBothInitialPlaybackAndDeferredReplacement() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback", upload)
        val replacement = LanQueueEdit("REPLACE", tracks = listOf(track(2)))
        assertNull(handoff.offer(replacement))

        handoff.clear()

        val acknowledged = handoff.takeReady(1)
        assertNull(acknowledged.initial)
        assertNull(acknowledged.edit)
        assertFalse(handoff.acknowledge(result(0, "SOURCE")))
        assertSame(replacement, handoff.offer(replacement))
    }

    @Test fun aMemberPlaylistThatBeatsTheInitialUploadKeepsTheHostsLatestIntentUntilItsSnapshot() {
        val sent = mutableListOf<Pair<String, LanMessage>>()
        val room = LanRoomEngine("room", "Room", LanClock { 0.0 }) { id, message -> sent += id to message }
        assertTrue(room.join("host", "Host", true))
        assertTrue(room.join("member", "Member", false))
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback", upload)
        assertNull(handoff.offer(LanQueueEdit("REPLACE", tracks = listOf(track(3)))))
        room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", tracks = listOf(track(2)))))
        assertEquals(1L, room.snapshot().queue?.revision)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = upload))
        val failure = sent.single { it.first == "host" && it.second.type == "LAN_QUEUE_EDIT_RESULT" }.second.queueEditResult!!
        assertEquals("STALE", failure.code)

        assertTrue(handoff.acknowledge(failure))
        assertNull(handoff.takeReady(0).edit)
        val latest = LanQueueEdit("REPLACE", tracks = listOf(track(4)), currentIndex = 0)
        assertNull(handoff.offer(latest))
        val acknowledged = handoff.takeReady(requireNotNull(room.snapshot().queue).revision)
        assertNull(acknowledged.initial)
        assertEquals(latest.copy(baseRevision = 1), acknowledged.edit)
        sent.clear()
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = requireNotNull(acknowledged.edit)))

        assertEquals("netease:4", room.snapshot().playback.track?.stableKey)
        assertEquals(2L, room.snapshot().queue?.revision)
        assertFalse(sent.any { it.second.type == "LAN_ERROR" })
    }

    @Test fun anInitialStaleResponseNeverRestartsTheOldSongEvenWithoutANewPlaylist() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback", upload)

        assertTrue(handoff.acknowledge(result(1, "STALE")))
        val acknowledged = handoff.takeReady(1)

        assertNull(acknowledged.initial)
        assertNull(acknowledged.edit)
    }

    @Test fun anOrdinaryStaleResponseDoesNotStartWaitingForAnInitialQueue() {
        val handoff = LanInitialQueueHandoff<String>()
        val edit = LanQueueEdit("REPLACE", baseRevision = 7, tracks = listOf(track(2)))

        assertFalse(handoff.acknowledge(result(7, "STALE")))

        assertSame(edit, handoff.offer(edit))
    }

    @Test fun nonStaleRejectionWaitsForTheConfirmedRevisionBeforeReleasingAnEdit() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback", upload)
        val replacement = LanQueueEdit("REPLACE", tracks = listOf(track(2)))
        assertNull(handoff.offer(replacement))

        assertTrue(handoff.acknowledge(result(7, "SOURCE")))
        assertNull(handoff.takeReady(6).edit)
        val acknowledged = handoff.takeReady(8)
        assertEquals(replacement.copy(baseRevision = 8), acknowledged.edit)
        assertNull(acknowledged.initial)
    }

    @Test fun reconnectRecoversTheExactUploadResultAndOnlyRepeatsAnUnobservedStart() {
        val room = LanRoomEngine("room", "Room", LanClock { 0.0 }) { _, _ -> }
        val handoff = LanInitialQueueHandoff<String>()
        val requestId = requireNotNull(upload.requestId)
        handoff.begin("old initial playback", upload)
        assertTrue(room.join("host", "Host", true))
        assertNull(room.initialQueueResult(requestId))
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = upload))
        room.leave("host")
        handoff.connectionLost()

        assertTrue(room.join("reconnected-host", "Host", true))
        val confirmed = requireNotNull(room.initialQueueResult(requestId))
        assertEquals(result(1), confirmed)
        assertTrue(handoff.acknowledge(confirmed))
        assertNull(handoff.takeReady(0).initial)
        assertEquals("old initial playback", handoff.takeReady(1).initial)

        handoff.connectionLost()
        assertEquals("old initial playback", handoff.takeReady(1).initial)
        handoff.playbackObserved()
        handoff.connectionLost()
        assertNull(handoff.takeReady(1).initial)
    }

    private fun result(revision: Long, code: String? = null) = LanQueueEditResult("initial", revision, code)

    private fun track(id: Int) = ListenTogetherTrack("netease:$id", "netease", "$id",
        name = "Song $id", artist = "Artist", durationMs = 180_000)
}
