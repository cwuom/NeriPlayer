package moe.ouom.neriplayer.lanltw.core

import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.protocol.LanCodec
import moe.ouom.neriplayer.lanltw.protocol.LanQueueTransfer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanQueueCapacityTest {
    @Test
    fun shortSongsAreLimitedByTheirNumberOnly() {
        val queue = queueOf(List(1_998) { track(it) })
        val offered = listOf(track(5_000), track(3), track(5_001), track(5_002), track(4))

        assertEquals("songs that are there already only move",
            listOf(5_000, 3, 5_001, 4).map(::track), LanQueueCapacity.fitting(queue, offered))
    }

    @Test
    fun whatFitsCanBeSentAndSoCanTheQueueItMakes() {
        // 首数远没到上限，歌名、歌手和专辑很长时先碰到的是字节上限
        val offered = List(1_500) { longTrack(it) }
        val queue = queueOf(List(10) { track(9_000 + it) })

        val fitting = LanQueueCapacity.fitting(queue, offered)

        assertTrue("${fitting.size}", fitting.size in 1 until offered.size)
        assertEquals(offered.take(fitting.size), fitting)
        val edit = LanMessage("LAN_QUEUE_EDIT", queueEdit = LanQueueEdit("INSERT", 1, tracks = fitting, placement = "next"))
        LanQueueTransfer.frames(edit)
        val sent = LanCodec.size(LanMessage("LAN_QUEUE_STATE", queueState = queueOf(queue.entries.map { it.track } + fitting)))
        assertTrue("$sent", sent <= LanQueueTransfer.MAX_BYTES)
        assertTrue("the room is put to use: $sent", sent > LanQueueTransfer.MAX_BYTES * 9 / 10)
    }

    @Test
    fun aRoomThatIsFullInBytesStillLetsItsOwnSongsMove() {
        val full = fullOf(List(1_500) { longTrack(it) })

        assertEquals(listOf(longTrack(7)), LanQueueCapacity.fitting(full, listOf(longTrack(2_000), longTrack(7), longTrack(2_001))))
    }

    @Test
    fun aSongThatGrewCountsWithItsNewSize() {
        val full = fullOf(List(1_500) { longTrack(it) }).entries.map { it.track }
        val queue = queueOf(full.dropLast(1) + track(4_000))
        val grown = longTrack(4_000).copy(album = "A".repeat(4_000))

        assertEquals(listOf(track(4_000)), LanQueueCapacity.fitting(queue, listOf(track(4_000))))
        assertEquals(emptyList<ListenTogetherTrack>(), LanQueueCapacity.fitting(queue, listOf(grown)))
    }

    /** 每首歌的大小是往多里估的，放完一轮还能再放几首，一直放到真的放不下 */
    private fun fullOf(tracks: List<ListenTogetherTrack>): LanQueueState {
        var queue = LanQueueState()
        while (true) {
            val queued = queue.entries.map { it.track }
            val more = LanQueueCapacity.fitting(queue, tracks.drop(queued.size))
            if (more.isEmpty()) return queue
            queue = queueOf(queued + more)
        }
    }

    private fun queueOf(tracks: List<ListenTogetherTrack>) = LanQueueState(
        revision = 1,
        entries = tracks.mapIndexed { index, track -> LanQueueEntry((index + 1).toString(36), track) },
        currentId = "1".takeIf { tracks.isNotEmpty() },
        acceptsBatch = true
    )

    private fun track(id: Int) =
        ListenTogetherTrack("netease:$id", "netease", "$id", name = "Song $id", artist = "Artist", durationMs = 10_000)

    private fun longTrack(id: Int) =
        track(id).copy(name = "N".repeat(512), artist = "R".repeat(512), album = "A".repeat(512))
}
