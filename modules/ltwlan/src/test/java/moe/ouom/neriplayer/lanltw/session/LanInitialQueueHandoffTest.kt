package moe.ouom.neriplayer.lanltw.session

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import org.junit.Assert.*
import org.junit.Test

class LanInitialQueueHandoffTest {
    @Test fun aPlaylistSelectedBeforeTheInitialSnapshotUsesTheAcknowledgedRevision() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("room", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback")
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track(1)))))
        val initialQueue = requireNotNull(room.snapshot().queue)
        val replacement = LanQueueEdit("REPLACE", tracks = listOf(track(2)), currentIndex = 0)

        assertNull(handoff.offer(replacement))
        assertEquals("netease:1", room.snapshot().queue?.entries?.single()?.track?.stableKey)
        val acknowledged = handoff.acknowledge(initialQueue.revision)
        assertNull(acknowledged.initial)
        assertEquals(1L, acknowledged.edit?.baseRevision)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = requireNotNull(acknowledged.edit)))

        assertEquals("netease:2", room.snapshot().playback.track?.stableKey)
        assertFalse(sent.any { it.type == "LAN_ERROR" })
        assertTrue(sent.any { it.type == "LAN_HOST_PLAY" && it.track?.stableKey == "netease:2" })
    }

    @Test fun onlyTheLatestPlaylistIsSentAfterInitialAcknowledgement() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback")
        val first = LanQueueEdit("REPLACE", tracks = listOf(track(2)))
        val latest = LanQueueEdit("REPLACE", tracks = listOf(track(3)), currentIndex = 0)

        assertNull(handoff.offer(first))
        assertNull(handoff.offer(latest))

        val acknowledged = handoff.acknowledge(7)
        assertNull(acknowledged.initial)
        assertEquals(latest.copy(baseRevision = 7), acknowledged.edit)
        assertNull(handoff.acknowledge(8).edit)
    }

    @Test fun normalInitialAcknowledgementStartsTheOriginalPlaybackOnce() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("initial playback")

        val acknowledged = handoff.acknowledge(1)

        assertEquals("initial playback", acknowledged.initial)
        assertNull(acknowledged.edit)
        assertNull(handoff.acknowledge(1).initial)
    }

    @Test fun aRejectedInitialQueueReleasesTheLatestPlaylistAtRevisionZero() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback")
        val replacement = LanQueueEdit("REPLACE", baseRevision = 15, tracks = listOf(track(2)))
        assertNull(handoff.offer(replacement))

        assertEquals(replacement.copy(baseRevision = 0), handoff.reject("SOURCE"))
        assertNull(handoff.acknowledge(1).initial)
        assertNull(handoff.reject("SOURCE"))
        assertSame(replacement, handoff.offer(replacement))
    }

    @Test fun leavingDropsBothInitialPlaybackAndDeferredReplacement() {
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback")
        val replacement = LanQueueEdit("REPLACE", tracks = listOf(track(2)))
        assertNull(handoff.offer(replacement))

        handoff.clear()

        val acknowledged = handoff.acknowledge(1)
        assertNull(acknowledged.initial)
        assertNull(acknowledged.edit)
        assertNull(handoff.reject("SOURCE"))
        assertSame(replacement, handoff.offer(replacement))
    }

    @Test fun aMemberPlaylistThatBeatsTheInitialUploadKeepsTheHostsLatestIntentUntilItsSnapshot() {
        val sent = mutableListOf<Pair<String, LanMessage>>()
        val room = LanRoomEngine("room", "Room", LanClock { 0.0 }) { id, message -> sent += id to message }
        assertTrue(room.join("host", "Host", true))
        assertTrue(room.join("member", "Member", false))
        val handoff = LanInitialQueueHandoff<String>()
        handoff.begin("old initial playback")
        assertNull(handoff.offer(LanQueueEdit("REPLACE", tracks = listOf(track(3)))))
        room.request("member", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REPLACE", tracks = listOf(track(2)))))
        assertEquals(1L, room.snapshot().queue?.revision)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track(1)))))
        val failure = sent.last { it.first == "host" && it.second.type == "LAN_ERROR" }.second
        assertEquals("STALE", failure.code)

        assertNull(handoff.reject(requireNotNull(failure.code)))
        val latest = LanQueueEdit("REPLACE", tracks = listOf(track(4)), currentIndex = 0)
        assertNull(handoff.offer(latest))
        val acknowledged = handoff.acknowledge(requireNotNull(room.snapshot().queue).revision)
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
        handoff.begin("old initial playback")

        assertNull(handoff.reject("STALE"))
        val acknowledged = handoff.acknowledge(1)

        assertNull(acknowledged.initial)
        assertNull(acknowledged.edit)
    }

    @Test fun anOrdinaryStaleResponseDoesNotStartWaitingForAnInitialQueue() {
        val handoff = LanInitialQueueHandoff<String>()
        val edit = LanQueueEdit("REPLACE", baseRevision = 7, tracks = listOf(track(2)))

        assertNull(handoff.reject("STALE"))

        assertSame(edit, handoff.offer(edit))
    }

    private fun track(id: Int) = ListenTogetherTrack("netease:$id", "netease", "$id",
        name = "Song $id", artist = "Artist", durationMs = 180_000)
}
