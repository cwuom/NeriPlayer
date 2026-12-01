package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanQueueOptimisticMovesTest {
    private val binding = LanPlayerQueueBinding
    private val first = song(1)
    private val second = song(2)
    private val third = song(3)
    private val sent = mutableListOf<LanQueueEdit>()
    private val projections = mutableListOf<Pair<List<SongItem>, Int>>()

    @After fun clear() = LanPlaybackBinding.clear()

    @Test fun aDropAtTheTopPublishesLocallyBeforeSendingTheAbsoluteMove() {
        val original = prepare()
        val events = mutableListOf<String>()
        binding.onProjectionChanged = { songs, index -> projections += songs to index; events += "projection" }
        binding.onCommand = { sent += it; events += "send" }

        assertTrue(binding.move(2, 0))

        assertEquals(listOf("projection", "send"), events)
        assertEquals(listOf(third, first, second), projections.single().first)
        assertEquals(2, projections.single().second)
        assertEquals("c", sent.single().targetId)
        assertEquals("prepend", sent.single().placement)
        assertNull(sent.single().anchorId)
        assertSame("pending feedback must not replace the confirmed room state", original, binding.state)
    }

    @Test fun anUnrelatedSnapshotRebasesPendingMovesInsteadOfFlashingBack() {
        val original = prepare()
        binding.move(2, 0)
        val concurrent = original.copy(revision = 8, entries = listOf(original.entries[1], original.entries[2], original.entries[0]))

        val displayed = binding.accept(concurrent, false) { error("all occurrences already have sources") }

        assertEquals(listOf(third, second, first), displayed)
        assertEquals(1, binding.currentIndex())
        assertSame(concurrent, binding.state)
    }

    @Test fun selectingAfterAnOptimisticMoveAddressesTheDisplayedOccurrence() {
        prepare()
        binding.move(2, 0)

        binding.playlist(listOf(third, first, second), 0, PlaybackCommandSource.LOCAL, true)

        assertEquals("SELECT", sent.last().type)
        assertEquals("c", sent.last().targetId)
    }

    @Test fun draggingOneRowToTheEndProducesAMoveInsteadOfAStaleWholeQueueReplacement() {
        prepare()

        assertTrue(binding.reorder(listOf(second, third, first), 0, PlaybackCommandSource.LOCAL))

        assertEquals("MOVE", sent.single().type)
        assertEquals("a", sent.single().targetId)
        assertEquals("end", sent.single().placement)
        assertEquals(listOf(second, third, first), projections.single().first)
    }

    @Test fun aResultThatArrivesBeforeItsSnapshotKeepsTheImmediateLocalOrder() {
        val original = prepare()
        binding.move(2, 0)
        binding.queueEditResult(LanQueueEditResult(checkNotNull(sent.single().requestId), 8))
        assertTrue(binding.hasPendingMoves)
        assertEquals(listOf(third, first, second), projections.last().first)

        binding.accept(original.copy(revision = 8, entries = listOf(original.entries[2], original.entries[0], original.entries[1])), false) {
            error("confirmed rows keep their sources")
        }

        assertFalse(binding.hasPendingMoves)
        assertEquals(2, binding.currentIndex())
    }

    @Test fun aLaterRemoteMoveWinsAfterTheLocalMoveHasBeenAcknowledged() {
        val original = prepare()
        binding.move(2, 0)
        binding.accept(original.copy(revision = 9), false) { error("known occurrence") }
        assertTrue(binding.hasPendingMoves)

        binding.queueEditResult(LanQueueEditResult(checkNotNull(sent.single().requestId), 8))

        assertFalse(binding.hasPendingMoves)
        assertEquals(listOf(first, second, third), projections.last().first)
    }

    @Test fun aRejectedMoveRollsBackAndDisconnectClearsAnyRemainingLocalIntent() {
        prepare()
        binding.move(2, 0)
        binding.queueEditResult(LanQueueEditResult(checkNotNull(sent.single().requestId), 7, "DENIED"))
        assertFalse(binding.hasPendingMoves)
        assertEquals(listOf(first, second, third), projections.last().first)
        binding.move(0, 2)

        binding.clearPendingMoves()

        assertFalse(binding.hasPendingMoves)
        assertEquals(listOf(first, second, third), projections.last().first)
    }

    @Test fun anAcknowledgementKeepsCoverAndLyricsReceivedWhileTheMoveWasPending() {
        val original = prepare()
        binding.move(2, 0)
        binding.accept(original.copy(revision = 8, entries = listOf(original.entries[2], original.entries[0], original.entries[1])), false) {
            error("known occurrence")
        }
        val fresh = second.copy(customCoverUrl = "/cache/latest-cover.png", userLyricOffsetMs = 45)
        binding.refreshVisibleSongs(listOf(third, first, fresh))

        binding.queueEditResult(LanQueueEditResult(checkNotNull(sent.single().requestId), 8))

        assertSame(fresh, projections.last().first[2])
        assertSame(fresh, binding.source(checkNotNull(LanPlaybackBinding.track(second))))
        binding.move(0, 2)
        binding.refreshVisibleSongs(listOf(first, fresh, third))
        binding.clearPendingMoves()
        assertSame(fresh, projections.last().first[2])
    }

    private fun prepare(): LanQueueState {
        val originals = listOf(first, second, third)
        val queue = LanQueueState(7, originals.mapIndexed { index, song ->
            LanQueueEntry(('a' + index).toString(), requireNotNull(LanPlaybackBinding.track(song)))
        }, "b")
        var index = 0
        binding.accept(queue, false) { originals[index++] }
        LanPlaybackBinding.command = { _, _, _ -> fail("queue edits use the queue channel") }
        binding.onCommand = { sent += it }
        binding.onProjectionChanged = { songs, current -> projections += songs to current }
        return queue
    }

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 0, 120_000, null,
        channelId = "netease", audioId = "$id")
}
