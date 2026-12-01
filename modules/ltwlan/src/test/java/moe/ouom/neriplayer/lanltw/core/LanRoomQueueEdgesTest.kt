package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.*
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test

class LanRoomQueueEdgesTest {
    @Test fun replacingCurrentReusesExistingIdsWithoutDuplicatingOrDroppingUnrelatedEntries() {
        val expected = mapOf(1 to listOf(1, 3), 2 to listOf(1, 2, 3), 3 to listOf(1, 3), 4 to listOf(1, 4, 3))
        for ((replacement, order) in expected) {
            val queue = queue(listOf(1, 2, 3), 1)
            val old = queue.state!!
            val changed = edit(queue, LanQueueEdit("REPLACE_CURRENT", tracks = listOf(track(replacement))))
            assertEquals(order.map { "netease:$it" }, keys(queue))
            assertTrue(changed.play)
            assertEquals("netease:$replacement", selected(queue)?.track?.stableKey)
            old.entries.firstOrNull { it.track.stableKey == "netease:$replacement" }?.let {
                assertEquals(it.id, queue.state!!.currentId)
            }
        }
        val empty = queue(emptyList())
        assertTrue(edit(empty, LanQueueEdit("REPLACE_CURRENT", tracks = listOf(track(4)))).play)
        assertEquals(listOf("netease:4"), keys(empty))
        assertEquals("INVALID", edit(empty, LanQueueEdit("REPLACE_CURRENT")).error)
        assertEquals("INVALID", edit(empty, LanQueueEdit("REPLACE_CURRENT", tracks = listOf(track(1), track(2)))).error)
    }

    @Test fun completeReorderPreservesDuplicateOccurrenceAndRejectsAmbiguousSets() {
        val queue = queue(listOf(1, 2, 2, 3), 2)
        val before = queue.state!!
        val ids = before.entries.map { it.id }
        val order = listOf(ids[3], ids[2], ids[0], ids[1])
        assertNull(edit(queue, LanQueueEdit("REORDER", ids = order)).error)
        assertEquals(order, queue.state!!.entries.map { it.id })
        assertEquals(ids[2], queue.state!!.currentId)
        for (invalid in listOf(order.drop(1), order.dropLast(1) + order.first(), order.dropLast(1) + "zz")) {
            val confirmed = queue.state
            assertEquals("STALE", edit(queue, LanQueueEdit("REORDER", ids = invalid)).error)
            assertEquals(confirmed, queue.state)
        }
    }

    @Test fun legacyTrackSelectionKeepsTheCurrentOccurrenceAndOnlyTheHostMayAppendUnknownSongs() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { 0.0 }) { _, m -> sent += m }
        room.join("h", "Host", true); room.join("m", "Member", false)
        room.request("h", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track(1), track(2), track(2)), currentIndex = 2)))
        val duplicateId = room.snapshot().queue!!.currentId
        room.request("h", LanMessage("PLAY", intent = "NEXT", track = track(2)))
        assertEquals(duplicateId, room.snapshot().queue!!.currentId)
        room.request("h", LanMessage("PLAY", intent = "NEXT", track = track(1)))
        assertEquals(room.snapshot().queue!!.entries.first().id, room.snapshot().queue!!.currentId)
        room.request("h", LanMessage("PLAY", intent = "NEXT", track = track(4)))
        assertEquals("netease:4", room.snapshot().playback.track?.stableKey)
        val before = room.snapshot().queue
        room.request("m", LanMessage("PLAY", intent = "NEXT", track = track(5)))
        assertEquals(before, room.snapshot().queue)
        assertEquals("SOURCE", sent.last().code)
        room.request("m", LanMessage("PLAY", intent = "NEXT", track = track(1)))
        assertEquals(room.snapshot().queue!!.entries.first().id, room.snapshot().queue!!.currentId)
    }

    @Test fun stepBoundariesRespectRepeatAllAndForceWhileNaturalCompletionRespectsRepeatOne() {
        val queue = queue(listOf(1, 2, 3), 1)
        assertNull(edit(queue, LanQueueEdit("STEP", placement = "previous")).error)
        assertEquals("netease:1", selected(queue)?.track?.stableKey)
        assertTrue(edit(queue, LanQueueEdit("STEP", placement = "previous")).pause)
        edit(queue, LanQueueEdit("MODE", repeatMode = 2))
        edit(queue, LanQueueEdit("STEP", placement = "previous"))
        assertEquals("netease:3", selected(queue)?.track?.stableKey)
        assertEquals("netease:1", queue.nextAfterEnd()?.track?.stableKey)
        edit(queue, LanQueueEdit("STEP", placement = "next"))
        assertEquals("netease:1", selected(queue)?.track?.stableKey)
        edit(queue, LanQueueEdit("SELECT", targetId = queue.state!!.entries.last().id))
        edit(queue, LanQueueEdit("MODE", repeatMode = 0))
        assertNull(queue.nextAfterEnd())
        edit(queue, LanQueueEdit("MODE", repeatMode = 1))
        assertEquals(selected(queue), queue.nextAfterEnd())
        edit(queue, LanQueueEdit("STEP", placement = "next_force"))
        assertEquals("netease:1", selected(queue)?.track?.stableKey)
        assertEquals("INVALID", edit(queue, LanQueueEdit("STEP", placement = "unknown")).error)
        assertNull(LanRoomQueue().nextAfterEnd())
        assertNull(queue(emptyList()).nextAfterEnd())
        assertTrue(edit(queue(emptyList()), LanQueueEdit("STEP", placement = "next")).pause)
    }

    @Test fun movePlacementsAndMissingAnchorsNeverChangeTheSelectedEntry() {
        val queue = queue(listOf(1, 2, 3), 1)
        val ids = queue.state!!.entries.map { it.id }
        edit(queue, LanQueueEdit("MOVE", targetId = ids[0], anchorId = ids[2], placement = "after"))
        assertEquals(listOf(ids[1], ids[2], ids[0]), queue.state!!.entries.map { it.id })
        edit(queue, LanQueueEdit("MOVE", targetId = ids[0], placement = "prepend"))
        assertEquals(ids, queue.state!!.entries.map { it.id })
        edit(queue, LanQueueEdit("MOVE", targetId = ids[0], anchorId = ids[0], placement = "before"))
        assertEquals(ids, queue.state!!.entries.map { it.id })
        for (command in listOf(LanQueueEdit("MOVE", targetId = "zz", placement = "end"),
            LanQueueEdit("MOVE", targetId = ids[0], anchorId = "zz", placement = "before"),
            LanQueueEdit("MOVE", targetId = ids[0], placement = "unknown"))) {
            assertEquals("STALE", edit(queue, command).error)
        }
        assertEquals(ids[1], queue.state!!.currentId)
    }

    @Test fun insertMovesExistingSongsAndReplacementRetainsTheirEntryIdentities() {
        val queue = queue(listOf(1, 2, 3))
        val before = queue.state!!
        edit(queue, LanQueueEdit("INSERT", tracks = listOf(track(3)), placement = "next"))
        assertEquals(listOf("netease:1", "netease:3", "netease:2"), keys(queue))
        edit(queue, LanQueueEdit("INSERT", tracks = listOf(track(3)), placement = "end"))
        assertEquals(listOf("netease:1", "netease:2", "netease:3"), keys(queue))
        edit(queue, LanQueueEdit("REPLACE", tracks = listOf(track(3), track(4), track(1)), currentIndex = 1))
        assertEquals(before.entries[2].id, queue.state!!.entries.first().id)
        assertEquals(before.entries[0].id, queue.state!!.entries.last().id)
        assertEquals("INVALID", edit(queue, LanQueueEdit("INSERT", tracks = listOf(track(1)), placement = "bad")).error)
        assertEquals("INVALID", edit(queue, LanQueueEdit("INSERT", placement = "next")).error)
        assertEquals("INVALID", edit(queue, LanQueueEdit("REPLACE", tracks = listOf(track(1)), currentIndex = 5)).error)
        edit(queue, LanQueueEdit("REPLACE", currentIndex = -1))
        assertTrue(queue.state!!.entries.isEmpty())
    }

    @Test fun invalidRequestsAreRejectedWithoutChangingConfirmedQueueOrModes() {
        val queue = queue(listOf(1, 2))
        val before = queue.state!!
        assertEquals("DENIED", queue.edit(LanQueueEdit("INITIAL"), host = false, allowed = true).error)
        assertEquals("DENIED", queue.edit(LanQueueEdit("MODE"), host = false, allowed = false).error)
        for (revision in listOf(-1L, before.revision + 1)) {
            assertEquals("STALE", queue.edit(LanQueueEdit("MODE", revision), host = true, allowed = true).error)
        }
        for (id in listOf("", "A", "!", "z".repeat(14))) {
            assertEquals("INVALID", edit(queue, LanQueueEdit("SELECT", targetId = id)).error)
            assertEquals("INVALID", edit(queue, LanQueueEdit("MOVE", anchorId = id)).error)
        }
        assertEquals("INVALID", edit(queue, LanQueueEdit("MODE", repeatMode = 3)).error)
        assertEquals("INVALID", edit(queue, LanQueueEdit("UNSUPPORTED")).error)
        assertEquals("INVALID", edit(queue, LanQueueEdit("INITIAL", tracks = listOf(track(1)))).error)
        assertEquals("QUEUE_LIMIT", edit(queue, LanQueueEdit("REPLACE", tracks = List(2001) { track(1) })).error)
        assertEquals(before, queue.state)
        edit(queue, LanQueueEdit("MODE", repeatMode = 2))
        edit(queue, LanQueueEdit("MODE", shuffleEnabled = false))
        assertEquals(2, queue.state!!.repeatMode)
    }

    @Test fun privateExistingSourcesCanBeReusedButNewPrivateAndMalformedTracksAreRejected() {
        val local = ListenTogetherTrack("local:one", "local", "one", name = "Local", artist = "Artist")
        val serverId = "a".repeat(64)
        val server = ListenTogetherTrack("subsonic:$serverId", "subsonic", serverId, name = "Server", artist = "Artist")
        val queue = LanRoomQueue()
        queue.edit(LanQueueEdit("INITIAL", tracks = listOf(local, server)), true, true)
        assertNull(queue.edit(LanQueueEdit("INSERT", queue.state!!.revision, tracks = listOf(local), placement = "end"), false, true).error)
        for (invalid in listOf(local.copy(stableKey = "local:two", audioId = "two"),
            server.copy(stableKey = "subsonic:" + "b".repeat(64), audioId = "b".repeat(64)),
            track(1).copy(stableKey = "netease:mismatch"), track(1).copy(artist = "x".repeat(513)),
            track(1).copy(album = "x".repeat(513)))) {
            assertEquals("SOURCE", queue.edit(LanQueueEdit("INSERT", queue.state!!.revision, tracks = listOf(invalid), placement = "end"), false, true).error)
        }
    }

    @Test fun missingQueueEditCannotChangeTheRoom() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        room.join("h", "Host", true)
        room.request("h", LanMessage("LAN_QUEUE_EDIT"))
        assertEquals("INVALID", sent.last().code)
        assertNull(room.snapshot().queue)
    }

    @Test fun restoringShufflePreservesSongsAddedAndRemovedWhileShuffleWasEnabled() {
        val queue = queue(listOf(1, 2, 3))
        val removed = queue.state!!.entries[1].id
        edit(queue, LanQueueEdit("MODE", shuffleEnabled = true))
        edit(queue, LanQueueEdit("INSERT", tracks = listOf(track(4)), placement = "end"))
        edit(queue, LanQueueEdit("REMOVE", ids = listOf(removed)))
        edit(queue, LanQueueEdit("MODE", shuffleEnabled = false))
        assertEquals(listOf("netease:1", "netease:3", "netease:4"), keys(queue))
    }

    @Test fun legacySelectionCanPopulateAnEmptyQueueButCannotExceedItsEntryLimit() {
        val queue = LanRoomQueue()
        assertTrue(queue.selectTrack(track(1), allowAppend = true))
        assertFalse(queue.selectTrack(track(2), allowAppend = false))
        assertEquals(listOf("netease:1"), keys(queue))
        val full = queue((1..2000).toList())
        assertFalse(full.selectTrack(track(2001), allowAppend = true))
        assertTrue(full.selectTrack(track(2000), allowAppend = false))
        assertEquals(2000, full.state!!.entries.size)
    }

    private fun queue(ids: List<Int>, index: Int = 0): LanRoomQueue = LanRoomQueue().also {
        assertNull(it.edit(LanQueueEdit("INITIAL", tracks = ids.map(::track), currentIndex = if (ids.isEmpty()) -1 else index), true, true).error)
    }
    private fun edit(queue: LanRoomQueue, edit: LanQueueEdit) = queue.edit(edit.copy(baseRevision = queue.state!!.revision), true, true)
    private fun selected(queue: LanRoomQueue) = queue.state!!.entries.firstOrNull { it.id == queue.state!!.currentId }
    private fun keys(queue: LanRoomQueue) = queue.state!!.entries.map { it.track.stableKey }
    private fun track(id: Int) = ListenTogetherTrack("netease:$id", "netease", "$id", name = "Song $id", artist = "Artist", durationMs = 120_000)
}
