package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.assertEquals
import org.junit.Test

/** 房间队列在两头再切歌会让所有人暂停，所以切之前要知道那一边还有没有 */
class LanQueueStepTest {
    private fun queue(size: Int, current: Int, repeat: Int = 0) = LanQueueState(
        entries = List(size) { LanQueueEntry("id$it", track("$it")) },
        currentId = "id$current", repeatMode = repeat
    )

    private fun track(id: String) = ListenTogetherTrack(
        stableKey = "song$id", channelId = "netease", audioId = id, name = "song $id", artist = "artist"
    )

    private fun LanQueueState.steps() = hasStep(forward = false) to hasStep(forward = true)

    @Test
    fun theEndsOfAQueueWithoutRepeatHaveNothingBeyond() {
        assertEquals(false to true, queue(3, 0).steps())
        assertEquals(true to true, queue(3, 1).steps())
        assertEquals(true to false, queue(3, 2).steps())
    }

    @Test
    fun bothRepeatModesGoRound() = listOf(1, 2).forEach { repeat ->
        assertEquals(true to true, queue(3, 0, repeat).steps())
        assertEquals(true to true, queue(3, 2, repeat).steps())
    }

    @Test
    fun aSingleSongAndAnUnknownPlaceCannotBeLeft() {
        assertEquals(false to false, queue(1, 0, repeat = 2).steps())
        assertEquals(false to false, queue(3, 9, repeat = 2).steps())
        assertEquals(false to false, LanQueueState().steps())
    }
}
