package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.*
import org.junit.Test

class LanQueuePendingMovesTest {
    private val pending = LanQueuePendingMoves()
    private val original = queue(7, "abc")

    @Test fun anAcceptedResultWaitsForTheMatchingSnapshotBeforeReleasingTheLocalProjection() {
        pending.stage(move("c", "prepend"), "request-a")
        pending.complete("request-a", 8, null)
        assertEquals("cab", order(pending.project(original)))

        assertEquals("cab", order(pending.project(queue(8, "cab"))))
        assertFalse(pending.hasPending)
        assertEquals("abc", order(pending.project(queue(9, "abc"))))
    }

    @Test fun aCoalescedSnapshotCanIncludeALaterRemoteMoveWithoutKeepingAnOldLocalIntentForever() {
        pending.stage(move("c", "prepend"), "request-a")
        val laterRemote = queue(9, "abc")
        assertEquals("cab", order(pending.project(laterRemote)))

        pending.complete("request-a", 8, null)

        assertEquals("abc", order(pending.project(laterRemote)))
        assertFalse(pending.hasPending)
    }

    @Test fun rejectingOneMoveRetainsLaterLocalMovesOnTheLatestRoomOrder() {
        pending.stage(move("c", "prepend"), "request-a")
        pending.stage(move("a", "end"), "request-b")

        pending.complete("request-a", 8, "DENIED")

        assertEquals("bca", order(pending.project(original)))
        assertTrue(pending.hasPending)
        pending.complete("request-b", 9, null)
        assertEquals("bca", order(pending.project(queue(9, "bca"))))
        assertFalse(pending.hasPending)
    }

    @Test fun aConcurrentRemovalNeverResurrectsTheMovedOccurrence() {
        pending.stage(move("c", "prepend"), "request-a")

        assertEquals("ab", order(pending.project(queue(8, "ab"))))
        pending.complete("request-a", 8, "STALE")
        assertFalse(pending.hasPending)
    }

    @Test fun rapidMovesOfTheSameRowKeepTheFinalPositionWhileEarlierConfirmationsArrive() {
        pending.stage(move("c", "prepend"), "request-a")
        pending.stage(move("c", "end"), "request-b")
        assertEquals("abc", order(pending.project(original)))
        pending.complete("request-a", 8, null)
        assertEquals("abc", order(pending.project(queue(8, "cab"))))
        pending.complete("request-b", 9, null)
        assertEquals("abc", order(pending.project(queue(9, "abc"))))
        assertFalse(pending.hasPending)
    }

    @Test fun anAbsoluteTopMoveSurvivesTheOldAnchorMovingOrLeaving() {
        pending.stage(move("c", "prepend").copy(anchorId = "a"), "request-a")
        assertEquals("cba", order(pending.project(queue(8, "bca"))))
        assertEquals("cb", order(pending.project(queue(9, "bc"))))
    }

    @Test fun pendingRequestsAreBoundedAndDisconnectClearsThem() {
        repeat(32) { assertTrue(pending.stage(move("c", "prepend"), "request-$it")) }
        assertFalse(pending.stage(move("c", "end"), "overflow"))
        assertTrue(pending.clear())
        assertFalse(pending.hasPending)
        pending.complete("request-0", 8, null)
        assertEquals(original, pending.project(original))
    }

    @Test fun aLegacyWholeOrderNeverDropsAConcurrentInsertionWhileItsRejectionIsInFlight() {
        pending.stage(LanQueueEdit("REORDER", ids = listOf("c", "b", "a")), "request-a")
        assertEquals("cba", order(pending.project(original)))
        val inserted = queue(8, "abcd")
        assertEquals("abcd", order(pending.project(inserted)))

        pending.complete("request-a", 8, "STALE")

        assertFalse(pending.hasPending)
        assertEquals(inserted, pending.project(inserted))
    }

    private fun move(target: String, placement: String) =
        LanQueueEdit("MOVE", targetId = target, placement = placement)

    private fun queue(revision: Long, order: String) = LanQueueState(revision,
        order.map { id -> LanQueueEntry(id.toString(), ListenTogetherTrack("netease:$id", "netease", id.toString(),
            name = "Song", artist = "Artist")) }, "b".takeIf { it in order })

    private fun order(queue: LanQueueState) = queue.entries.joinToString("") { it.id }
}
