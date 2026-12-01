package moe.ouom.neriplayer.ui.screen.nowplaying

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayItem
import org.junit.Assert.*
import org.junit.Test

class LanQueueReorderFeedbackTest {
    @Test fun duplicateRoomRowsKeepTheirOccurrenceKeysWhenAnAcknowledgementReordersThem() {
        val repeated = SongItem(1, "Repeated", "Artist", "Album", 0, 120_000, null,
            channelId = "netease", audioId = "1")
        val initial = listOf(PlayerQueueDisplayItem(0, repeated, "room-a"), PlayerQueueDisplayItem(1, repeated, "room-b"))
        val confirmed = initial.reversed().mapIndexed { index, row -> row.copy(queueIndex = index) }

        val before = buildNowPlayingQueueEntriesFromDisplayItems(initial)
        val after = buildNowPlayingQueueEntriesFromDisplayItems(confirmed)

        assertNotEquals(before[0].key, before[1].key)
        assertEquals("the moved duplicate must retain its row identity", before[1].key, after[0].key)
        assertEquals(before[0].key, after[1].key)
    }

    @Test fun aRoomDragUsesOneAbsoluteMoveAndKeepsItsLocalFeedbackUntilConfirmation() {
        val source = roomEntries("abc")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[2].key, source[0].key)
        var move: NowPlayingRoomQueueMove? = null

        owner.finish(true, source[1].key, 1, source, commitRoomMove = { move = it; true }) { _, _ ->
            error("a room drag must not submit a whole stale queue")
        }

        assertEquals(NowPlayingRoomQueueMove("c", null, "prepend"), move)
        assertEquals(listOf("c", "a", "b"), owner.entries.map { it.occurrenceId })
        assertFalse(owner.isDirty)
        val confirmed = roomEntries("cab")
        owner.sync(confirmed)
        assertEquals(confirmed, owner.entries.toList())
    }

    @Test fun droppingAtTheEndDoesNotDependOnAnAnchorAnotherDeviceCanMove() {
        val source = roomEntries("abc")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[0].key, source[2].key)
        var move: NowPlayingRoomQueueMove? = null

        owner.finish(true, source[1].key, 1, source, commitRoomMove = { move = it; true }) { _, _ -> false }

        assertEquals(NowPlayingRoomQueueMove("a", null, "end"), move)
        assertEquals(listOf("b", "c", "a"), owner.entries.map { it.occurrenceId })
    }

    @Test fun aConcurrentRemovalCannotBeReintroducedByFinishingAnOlderDrag() {
        val source = roomEntries("abcd")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[3].key, source[1].key)
        val latest = roomEntries("acb")
        var move: NowPlayingRoomQueueMove? = null

        owner.finish(true, source[1].key, 1, latest, commitRoomMove = { move = it; false }) { _, _ ->
            error("the missing occurrence must not become a replacement playlist")
        }

        assertEquals(NowPlayingRoomQueueMove("d", "a", "after"), move)
        assertEquals(latest, owner.entries.toList())
        assertFalse(owner.isDirty)
    }

    @Test fun aMiddleDropUsesThePreviousSurvivingOccurrence() {
        val source = roomEntries("abcde")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[4].key, source[1].key)

        val move = finishRoomMove(owner, source)

        assertEquals(NowPlayingRoomQueueMove("e", "a", "after"), move)
        assertEquals(listOf("a", "e", "b", "c", "d"), owner.entries.map { it.occurrenceId })
    }

    @Test fun aRemovedPreviousAnchorFallsBackToTheNearestEarlierSurvivor() {
        val source = roomEntries("abcdef")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[5].key, source[3].key)
        val latest = roomEntries("abdef")

        val move = finishRoomMove(owner, latest)

        assertEquals(NowPlayingRoomQueueMove("f", "b", "after"), move)
        assertFalse(owner.isDirty)
    }

    @Test fun removingEveryEarlierAnchorPlacesTheDropBeforeTheNextSurvivor() {
        val source = roomEntries("abcdef")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[5].key, source[3].key)
        val latest = roomEntries("def")

        val move = finishRoomMove(owner, latest)

        assertEquals(NowPlayingRoomQueueMove("f", "d", "before"), move)
    }

    @Test fun aRemovedNextAnchorIsSkippedWhenNoEarlierAnchorSurvives() {
        val source = roomEntries("abcdef")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[5].key, source[3].key)
        val latest = roomEntries("ef")

        val move = finishRoomMove(owner, latest)

        assertEquals(NowPlayingRoomQueueMove("f", "e", "before"), move)
    }

    @Test fun removingEveryNeighborLeavesAnAbsolutePrependInsteadOfAStaleAnchor() {
        val source = roomEntries("abcdef")
        val owner = NowPlayingQueueReorderOwner(source)
        owner.move(true, source[5].key, source[3].key)
        val latest = roomEntries("f")

        val move = finishRoomMove(owner, latest)

        assertEquals(NowPlayingRoomQueueMove("f", null, "prepend"), move)
    }

    private fun finishRoomMove(
        owner: NowPlayingQueueReorderOwner,
        source: List<NowPlayingQueueEntry>
    ): NowPlayingRoomQueueMove {
        var move: NowPlayingRoomQueueMove? = null
        owner.finish(true, null, 0, source, commitRoomMove = { move = it; true }) { _, _ ->
            error("a room drag must not submit a whole stale queue")
        }
        return requireNotNull(move)
    }

    private fun roomEntries(order: String): List<NowPlayingQueueEntry> =
        buildNowPlayingQueueEntriesFromDisplayItems(order.mapIndexed { index, id ->
            PlayerQueueDisplayItem(index, SongItem(id.code.toLong(), "Song $id", "Artist", "Album", 0, 120_000, null,
                channelId = "netease", audioId = id.code.toString()), id.toString())
        })
}
