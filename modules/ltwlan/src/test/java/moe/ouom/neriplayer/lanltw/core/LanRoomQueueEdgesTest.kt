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

    @Test fun replacingTheCurrentSongUpdatesOnlyItsOccurrence() {
        val queue = queue(listOf(1, 2, 1, 3), index = 2)
        val before = requireNotNull(queue.state)
        val updatedTrack = track(1).copy(name = "Updated")

        val change = edit(queue, LanQueueEdit("REPLACE_CURRENT", tracks = listOf(updatedTrack)))

        val after = requireNotNull(queue.state)
        assertNull(change.error)
        assertFalse(change.currentChanged)
        assertEquals(before.currentId, after.currentId)
        assertEquals(before.entries.map { it.id }, after.entries.map { it.id })
        assertEquals(listOf("Song 1", "Song 2", "Updated", "Song 3"), after.entries.map { it.track.name })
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

    @Test fun manualStepsWrapInRepeatOneLikeTheLocalQueue() {
        val queue = queue(listOf(1, 2, 3), 2)
        edit(queue, LanQueueEdit("MODE", repeatMode = 1))
        val next = edit(queue, LanQueueEdit("STEP", placement = "next"))
        assertFalse(next.pause)
        assertTrue(next.play)
        assertEquals("netease:1", selected(queue)?.track?.stableKey)
        assertEquals(selected(queue), queue.nextAfterEnd())
        assertFalse(edit(queue, LanQueueEdit("STEP", placement = "previous")).pause)
        assertEquals("netease:3", selected(queue)?.track?.stableKey)
        edit(queue, LanQueueEdit("MODE", repeatMode = 0))
        assertTrue(edit(queue, LanQueueEdit("STEP", placement = "next")).pause)
        assertEquals("netease:3", selected(queue)?.track?.stableKey)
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

    @Test fun insertingManySongsKeepsTheirOrderAndMovesTheOnesAlreadyQueued() {
        for ((placement, order) in mapOf("next" to listOf(1, 2, 5, 3, 6, 4), "end" to listOf(1, 2, 4, 5, 3, 6))) {
            val queue = queue(listOf(1, 2, 3, 4), 1)
            val before = queue.state!!
            assertTrue(before.acceptsBatch)
            val change = edit(queue, LanQueueEdit("INSERT", tracks = listOf(5, 3, 2, 6, 5).map(::track), placement = placement))
            assertEquals(placement, order.map { "netease:$it" }, keys(queue))
            assertEquals(before.revision + 1, queue.state!!.revision)
            assertEquals(before.currentId, queue.state!!.currentId)
            assertEquals(before.entries[2].id, queue.state!!.entries.first { it.track.stableKey == "netease:3" }.id)
            assertFalse(change.play || change.currentChanged || change.pause)
        }
    }

    @Test fun insertingManySongsLeavesOtherCopiesInTheQueueAsSingleInsertsDo() {
        for (placement in listOf("next", "end")) {
            val batch = queue(listOf(1, 2, 2, 3), 0)
            val single = queue(listOf(1, 2, 2, 3), 0)
            val copies = batch.state!!.entries.map { it.id }
            val chosen = listOf(2, 3).map(::track)
            assertNull(edit(batch, LanQueueEdit("INSERT", tracks = chosen, placement = placement)).error)
            for (track in if (placement == "next") chosen.asReversed() else chosen) edit(single, LanQueueEdit("INSERT", tracks = listOf(track), placement = placement))
            assertEquals(placement, keys(single), keys(batch))
            assertEquals("nobody loses an entry they can still see", copies.toSet(), batch.state!!.entries.map { it.id }.toSet())
        }
    }

    @Test fun insertingManySongsIntoAnEmptyQueueStartsWithTheFirst() {
        for (placement in listOf("next", "end")) {
            val queue = queue(emptyList())
            assertTrue(edit(queue, LanQueueEdit("INSERT", tracks = listOf(4, 5, 6).map(::track), placement = placement)).play)
            assertEquals(listOf("netease:4", "netease:5", "netease:6"), keys(queue))
            assertEquals("netease:4", selected(queue)?.track?.stableKey)
        }
    }

    @Test fun manySongsAreTakenOrRefusedTogether() {
        val full = queue((1..1999).toList())
        val before = full.state
        assertEquals("QUEUE_LIMIT", edit(full, LanQueueEdit("INSERT", tracks = listOf(track(2001), track(2002)), placement = "end")).error)
        assertEquals(before, full.state)
        assertNull(edit(full, LanQueueEdit("INSERT", tracks = listOf(track(2001), track(7)), placement = "end")).error)
        assertEquals(2000, full.state!!.entries.size)
        val mixed = listOf(track(1), track(2).copy(stableKey = "netease:mismatch"))
        assertEquals("SOURCE", edit(queue(listOf(3)), LanQueueEdit("INSERT", tracks = mixed, placement = "end")).error)
        assertEquals("INVALID", edit(queue(listOf(3)), LanQueueEdit("INSERT", tracks = listOf(track(1), track(2)), placement = "bad")).error)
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

    @Test fun nextDoesNotAppendWhenTheNewSnapshotWouldExceedTheByteLimit() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        val longTrack = track(1).copy(name = "中".repeat(512), artist = "文".repeat(512))
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INITIAL", tracks = List(656) { longTrack })))
        val before = room.snapshot()
        assertEquals(656, before.queue?.entries?.size)
        sent.clear()

        room.request("host", LanMessage("PLAY", intent = "NEXT",
            track = longTrack.copy(stableKey = "netease:2", audioId = "2")))

        assertEquals(before, room.snapshot())
        assertEquals(listOf("LAN_ERROR"), sent.map { it.type })
    }

    @Test fun delayedInitialStartCannotRestoreAnOccurrenceRemovedAfterUpload() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        room.request("host", LanMessage("LAN_QUEUE_EDIT",
            queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track(1)), requestId = "initial")))
        val committed = requireNotNull(room.snapshot().queue)
        room.request("host", LanMessage("LAN_QUEUE_EDIT",
            queueEdit = LanQueueEdit("REMOVE", committed.revision, ids = committed.entries.map { it.id })))
        val cleared = room.snapshot()
        assertTrue(cleared.queue?.entries?.isEmpty() == true)
        sent.clear()

        room.request("host", LanMessage("PLAY", intent = "START_PAUSED", track = track(1),
            queueRevision = committed.revision, queueCurrentId = committed.currentId))

        assertEquals(cleared, room.snapshot())
        assertEquals("STALE", sent.single().code)
    }

    @Test fun delayedInitialStartStillUsesASameOccurrenceMovedAfterUpload() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        room.request("host", LanMessage("LAN_QUEUE_EDIT",
            queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track(1), track(2)), requestId = "initial")))
        val committed = requireNotNull(room.snapshot().queue)
        room.request("host", LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("REORDER", committed.revision,
            ids = committed.entries.map { it.id }.reversed())))
        val reordered = requireNotNull(room.snapshot().queue)
        sent.clear()

        room.request("host", LanMessage("PLAY", intent = "START_PAUSED", track = track(1), trackTimeSeconds = 25.0,
            queueRevision = committed.revision, queueCurrentId = committed.currentId))

        assertEquals(reordered, room.snapshot().queue)
        assertEquals("netease:1", sent.single { it.type == "LAN_HOST_PLAY" }.track?.stableKey)
        assertEquals(25.0, room.snapshot().playback.positionSeconds, 0.0)
        assertTrue(room.snapshot().playback.preparing)
        assertFalse(room.snapshot().playback.playAfterPreparation)
    }

    @Test fun initialStartRejectsFutureQueueRevisionsOtherOccurrencesAndOtherSongs() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        room.request("host", LanMessage("LAN_QUEUE_EDIT",
            queueEdit = LanQueueEdit("INITIAL", tracks = listOf(track(1), track(1), track(2)), requestId = "initial")))
        val before = room.snapshot()
        val queue = requireNotNull(before.queue)
        val start = LanMessage("PLAY", intent = "START", track = track(1), queueRevision = queue.revision,
            queueCurrentId = queue.currentId)
        for (invalid in listOf(start.copy(queueRevision = queue.revision + 1), start.copy(queueCurrentId = queue.entries[1].id),
            start.copy(track = track(2)), start.copy(track = null))) {
            sent.clear()
            room.request("host", invalid)
            assertEquals(before, room.snapshot())
            assertEquals("STALE", sent.single().code)
        }
    }

    @Test fun anInitialStartWithoutAQueueCannotClaimAConfirmedQueueRevisionOrOccurrence() {
        val sent = mutableListOf<LanMessage>()
        val room = LanRoomEngine("r", "Room", LanClock { 0.0 }) { _, message -> sent += message }
        assertTrue(room.join("host", "Host", true))
        val start = LanMessage("PLAY", intent = "START_PAUSED", track = track(1), queueRevision = 0)
        for (invalid in listOf(start.copy(queueRevision = 1), start.copy(queueCurrentId = "1"))) {
            sent.clear()
            room.request("host", invalid)
            assertNull(room.snapshot().playback.track)
            assertEquals("STALE", sent.single().code)
        }
        sent.clear()
        room.request("host", start)
        assertNull(room.snapshot().queue)
        assertEquals("netease:1", sent.single { it.type == "LAN_HOST_PLAY" }.track?.stableKey)
    }

    private fun queue(ids: List<Int>, index: Int = 0): LanRoomQueue = LanRoomQueue().also {
        assertNull(it.edit(LanQueueEdit("INITIAL", tracks = ids.map(::track), currentIndex = if (ids.isEmpty()) -1 else index), true, true).error)
    }
    private fun edit(queue: LanRoomQueue, edit: LanQueueEdit) = queue.edit(edit.copy(baseRevision = queue.state!!.revision), true, true)
    private fun selected(queue: LanRoomQueue) = queue.state!!.entries.firstOrNull { it.id == queue.state!!.currentId }
    private fun keys(queue: LanRoomQueue) = queue.state!!.entries.map { it.track.stableKey }
    private fun track(id: Int) = ListenTogetherTrack("netease:$id", "netease", "$id", name = "Song $id", artist = "Artist", durationMs = 120_000)
}
