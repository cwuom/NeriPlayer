package moe.ouom.neriplayer.engine.lan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanRoomPolicy

class RoomQueueTest {
    private val sent = mutableListOf<LanQueueEdit>()
    private val queue = RoomQueue { sent += it }

    private fun track(id: Int) = ListenTogetherTrack("netease:$id", "netease", "$id", name = "歌 $id", artist = "歌手")
    private fun state(revision: Long, vararg ids: String, current: String? = ids.firstOrNull(), repeat: Int = 0) =
        LanQueueState(revision = revision, entries = ids.mapIndexed { index, id -> LanQueueEntry(id, track(index)) }, currentId = current, repeatMode = repeat)
    private val shown get() = queue.shown?.entries?.map { it.id }

    @Test
    fun olderQueuesAreIgnored() {
        assertTrue(queue.accept(state(3, "a", "b")))
        assertFalse(queue.accept(state(2, "c")))
        assertFalse(queue.accept(state(3, "c")))
        assertEquals(listOf("a", "b"), shown)
        assertEquals("a", queue.current?.id)
    }

    @Test
    fun movesShowAtOnceAndGoBackWhenRefused() {
        queue.accept(state(1, "a", "b", "c"))
        queue.move("c", "a", isAfter = false)
        assertEquals(listOf("c", "a", "b"), shown)
        assertEquals("MOVE", sent.single().type)
        assertEquals(1, sent.single().baseRevision)
        assertTrue(queue.finish(LanQueueEditResult(checkNotNull(sent.single().requestId), 1, "DENIED")))
        assertEquals(listOf("a", "b", "c"), shown)
        queue.reorder(listOf("b", "a", "c"))
        queue.accept(state(2, "b", "a", "c", current = "a"))
        queue.finish(LanQueueEditResult(checkNotNull(sent.last().requestId), 2, null))
        assertEquals(listOf("b", "a", "c"), shown)
    }

    @Test
    fun songsPlayedNextSayWhomTheyFollow() {
        queue.accept(state(1, "a", "b", "c", "d", current = "b"))
        queue.moveNext(listOf("d", "b", "a"))
        assertEquals(listOf("b", "d", "a", "c"), shown)
        // 不带整张顺序，队列在路上变了也还作数
        assertEquals(listOf("MOVE d after b", "MOVE a after d"), sent.map { "${it.type} ${it.targetId} ${it.placement} ${it.anchorId}" })
        queue.accept(state(2, "a", "b", "d", current = "b"))
        assertEquals(listOf("b", "d", "a"), shown)
        sent.forEach { queue.finish(LanQueueEditResult(checkNotNull(it.requestId), 3, null)) }
        queue.accept(state(3, "a", "b", current = null))
        queue.moveNext(listOf("b"))
        assertEquals("prepend" to null, sent.last().placement to sent.last().anchorId)
    }

    @Test
    fun manySongsPlayedNextGoAsOneOrder() {
        val ids = ('a'..'l').map { it.toString() }
        queue.accept(state(1, *ids.toTypedArray(), current = "b"))
        queue.moveNext(ids.drop(2).reversed())
        assertEquals("REORDER", sent.single().type)
        assertEquals(listOf("a", "b") + ids.drop(2).reversed(), shown)
    }

    @Test
    fun manySongsGoOneByOneInTheRightOrder() {
        queue.accept(state(1, "a"))
        queue.insert((1..10).map(::track), isNext = true)
        // 都插在当前歌后面，最后一首要最先去
        assertEquals(8, sent.size)
        assertEquals("10", sent.first().tracks.single().audioId)
        queue.finish(LanQueueEditResult(checkNotNull(sent.first().requestId), 2, null))
        assertEquals(9, sent.size)
        assertEquals("2", sent.last().tracks.single().audioId)
        queue.finish(LanQueueEditResult(checkNotNull(sent[1].requestId), 2, "DENIED"))
        queue.finish(LanQueueEditResult(checkNotNull(sent[2].requestId), 2, null))
        assertEquals(9, sent.size, "被拒绝以后剩下的不再发")
    }

    @Test
    fun aHostThatTakesManyGetsThemInOneMessage() {
        // 队列里只剩两个空位，已经排着的只是挪动
        val ids = (0 until LanRoomPolicy.MAX_QUEUE_SONGS - 2).map { it.toString(36) }.toTypedArray()
        queue.accept(state(1, *ids).copy(acceptsBatch = true))
        val refused = queue.insert(listOf(0, 9_001, 3, 9_002, 9_001, 9_003).map(::track), isNext = true)
        val edit = sent.single()
        assertEquals(Triple("INSERT", "next", 1L), Triple(edit.type, edit.placement, edit.baseRevision))
        assertEquals(listOf("9001", "3", "9002"), edit.tracks.map { it.audioId }, "先后不变，正在放的不交")
        assertEquals(1, refused)
        queue.accept(state(2, *ids, "x", "y").copy(acceptsBatch = true))
        assertEquals(1, queue.insert(listOf(track(9_004)), isNext = false))
        assertEquals(1, sent.size, "一首都放不下就不发")
    }

    @Test
    fun previousOnTheFirstSongGoesToTheLast() {
        queue.accept(state(1, "a", "b", "c"))
        queue.step(-1)
        assertEquals("SELECT" to "c", sent.last().type to sent.last().targetId)
        queue.accept(state(2, "a", "b", "c", repeat = 2))
        queue.step(-1)
        assertEquals("STEP" to "previous", sent.last().type to sent.last().placement)
        queue.step(1)
        assertEquals("STEP" to "next_force", sent.last().type to sent.last().placement)
    }

    @Test
    fun lostConnectionDropsWhatWasStillWaiting() {
        queue.accept(state(1, "a", "b"))
        queue.move("b", "a", isAfter = false)
        queue.insert((1..10).map(::track), isNext = false)
        queue.forgetPending()
        assertEquals(listOf("a", "b"), shown)
        val before = sent.size
        queue.insert(listOf(track(20)), isNext = false)
        assertEquals(before + 1, sent.size)
    }

    @Test
    fun nothingHappensBeforeTheFirstQueueArrives() {
        queue.step(-1)
        queue.move("a", "b", isAfter = true)
        assertNull(queue.current)
        assertTrue(sent.isEmpty())
    }
}
