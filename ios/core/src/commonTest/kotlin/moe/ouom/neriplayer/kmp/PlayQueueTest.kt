package moe.ouom.neriplayer.kmp

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.ouom.neriplayer.kmp.playback.NoSkips
import moe.ouom.neriplayer.kmp.playback.PlayQueue
import moe.ouom.neriplayer.kmp.playback.QueueSkips
import moe.ouom.neriplayer.kmp.playback.RepeatMode

class PlayQueueTest {
    private val five = PlayQueue().replace(songs(5), 1)
    private fun PlayQueue.ids() = songs.map { it.id }

    @Test
    fun duplicatesCollapseButKeepTheTappedSong() {
        val queue = PlayQueue().replace(listOf(song("1"), song("2"), song("1"), song("3")), 3)
        assertEquals(listOf("1", "2", "3"), queue.ids())
        assertEquals("3", queue.current?.id)
    }

    @Test
    fun advanceStopsWrapsOrRepeats() {
        val last = five.copy(index = 4)
        assertNull(last.advance())
        assertEquals(0, last.copy(repeat = RepeatMode.ALL).advance()?.index)
        assertEquals(4, last.copy(repeat = RepeatMode.ONE).advance()?.index)
        assertEquals(0, last.skipForward()?.index)
        assertEquals(4, five.copy(index = 0).skipBackward()?.index)
    }

    /** 跳过名字在 [ids] 里的歌 */
    private fun PlayQueue.without(vararg ids: String): QueueSkips = { songs[it].id in ids }

    @Test
    fun skippedSongsAreSteppedOverInBothDirections() {
        assertEquals("5", five.run { advance(without("3", "4")) }?.current?.id)
        assertEquals("5", five.run { upcoming(without("3", "4")) }?.id)
        assertEquals("5", five.run { skipBackward(without("1")) }?.current?.id)
        assertEquals("1", five.copy(index = 3).run { skipBackward(without("2", "3")) }?.current?.id)
        // 后面只剩要跳过的，就是放完了。循环时绕回开头，也不从要跳过的开始
        assertNull(five.run { advance(without("3", "4", "5")) })
        val looped = five.copy(repeat = RepeatMode.ALL)
        assertEquals("2", looped.run { advance(without("1", "3", "4", "5")) }?.current?.id)
        assertNull(looped.run { upcoming(without("1", "3", "4", "5")) }, "绕一圈又是自己")
        assertEquals("3", looped.copy(index = 4).run { upcoming(without("1", "2")) }?.id)
        assertEquals("2", five.copy(repeat = RepeatMode.ONE).run { advance(without("2")) }?.current?.id, "单曲循环不受影响")
    }

    @Test
    fun theSongsBesideAreTheOnesSteppingWouldPlay() {
        fun PlayQueue.beside(distance: Int, vararg ids: String) = indexBeside(distance, without(*ids))?.let { songs[it].id }
        assertEquals(listOf("4", "5", "1", "5"), listOf(1, 2, 3, -2).map { five.beside(it, "3") })
        assertNull(five.beside(1, "1", "3", "4", "5"))
        assertNull(five.copy(shuffled = true, index = 3).beside(1, "5"), "要等重新洗牌")
        assertEquals("5", five.copy(shuffled = true, index = 0).beside(-1), "往前绕不洗牌")
        assertNull(PlayQueue().indexBeside(1))
        assertNull(PlayQueue().replace(songs(1), 0).indexBeside(1))
    }

    @Test
    fun aNewShuffledRoundStartsWithASongThatMayPlay() = repeat(50) { seed ->
        val end = five.shuffle(Random(seed)).copy(index = 4, repeat = RepeatMode.ALL)
        val finished = end.current!!.id
        val skipped = end.songs.first { it.id != finished }.id
        // 洗牌以后位置变了，看的还得是原来那几首
        val next = end.run { advance(without(skipped), Random(seed + 1000)) }!!
        assertTrue(next.current?.id !in setOf(skipped, finished))
        assertEquals(end.ids().toSet(), next.ids().toSet())
        assertTrue(next.ids().take(next.index).all { it == skipped })
    }

    @Test
    fun theSongsPassedOnTheWayAreKnown() {
        fun passed(from: PlayQueue, to: PlayQueue) = to.passedSince(from).map { it.id }
        assertEquals(listOf("3", "4"), passed(five, five.copy(index = 4)))
        assertEquals(listOf("5", "1"), passed(five.copy(index = 3), five.copy(index = 1)))
        assertEquals(listOf("3"), five.run { skippedAhead(without("3", "5")) }.map { it.id })
    }

    @Test
    fun removingTheCurrentSongSettlesOnOneThatMayPlay() {
        fun left(index: Int, vararg ids: String) = five.copy(index = index).run { remove(songs[index].key) }.run { settled(without(*ids)) }.current?.id
        assertEquals("4", left(1, "3"))
        assertEquals("1", left(1, "3", "4", "5"), "后面没有了就往前找")
        assertEquals("4", left(4))
        assertEquals("3", left(4, "4"))
        assertNull(PlayQueue().settled(NoSkips).current)
    }

    @Test
    fun shuffleKeepsCurrentFirstAndUndoRestoresOrder() {
        val shuffled = five.shuffle(Random(3))
        assertEquals("2", shuffled.current?.id)
        assertEquals(0, shuffled.index)
        assertEquals(five.ids().toSet(), shuffled.ids().toSet())
        val grown = shuffled.append(listOf(song("9")))
        val restored = grown.unshuffle()
        assertEquals(listOf("1", "2", "3", "4", "5", "9"), restored.ids())
        assertEquals("2", restored.current?.id)
    }

    @Test
    fun shuffledWrapNeverRepeatsTheSongThatJustEnded() = repeat(50) { seed ->
        val end = five.shuffle(Random(seed)).copy(index = 4, repeat = RepeatMode.ALL)
        val next = end.advance(random = Random(seed + 1000))!!
        assertNotEquals(end.current?.key, next.current?.key)
        assertEquals(5, next.songs.size)
    }

    @Test
    fun insertNextMovesExistingSongs() {
        val queue = five.insertNext(listOf(song("1"), song("8"), song("2")))
        assertEquals(listOf("2", "1", "8", "3", "4", "5"), queue.ids())
        assertEquals("2", queue.current?.id)
        assertEquals("1", queue.upcoming()?.id)
    }

    /** 正在放的留在原处，已经排着的挪到最后，没有第二份 */
    @Test
    fun enqueueMovesExistingSongsToTheEnd() {
        val queue = five.jumpTo(1)!!.enqueue(listOf(song("3"), song("8"), song("2"), song("1"), song("8")))
        assertEquals(listOf("2", "4", "5", "3", "8", "1"), queue.ids())
        assertEquals("2", queue.current?.id)
        assertEquals("1", PlayQueue().enqueue(songs(2)).current?.id)
    }

    @Test
    fun insertIntoEmptyQueueSelectsTheFirst() {
        assertEquals("1", PlayQueue().insertNext(songs(2)).current?.id)
        assertEquals("1", PlayQueue().append(songs(2)).current?.id)
    }

    @Test
    fun removeAndMoveKeepPointingAtTheSameSong() {
        assertEquals("2", five.remove("netease:1").current?.id)
        assertEquals("2", five.remove("netease:5").current?.id)
        assertEquals("3", five.remove("netease:2").current?.id)
        assertEquals("4", five.copy(index = 4).remove("netease:5").current?.id)
        assertEquals("2", five.move(1, 4).current?.id)
        assertEquals("2", five.move(4, 0).current?.id)
        assertEquals(-1, PlayQueue().replace(songs(1), 0).remove("netease:1").index)
    }

    @Test
    fun upcomingIsOnlyReportedWhenItIsCertain() {
        assertNull(five.copy(repeat = RepeatMode.ONE).upcoming())
        assertNull(five.copy(index = 4).upcoming())
        assertEquals("1", five.copy(index = 4, repeat = RepeatMode.ALL).upcoming()?.id)
        assertNull(five.copy(index = 4, repeat = RepeatMode.ALL, shuffled = true).upcoming())
        assertTrue(PlayQueue().replace(songs(1), 0).copy(repeat = RepeatMode.ALL).upcoming() == null)
    }

    @Test
    fun recommendationsSitBehindTheCurrentSongAndLeaveWithTheMode() {
        val base = PlayQueue().replace(songs(4), 1).startHeartbeat()
        val first = base.addRecommendations(listOf(song("r1"), song("3"), song("r2")))
        assertEquals(listOf("1", "2", "r1", "r2", "3", "4"), first.songs.map { it.id })
        assertEquals(2, first.recommendedAhead)
        val second = first.jumpTo(2)!!.addRecommendations(listOf(song("r3")))
        assertEquals(listOf("1", "2", "r1", "r2", "r3", "3", "4"), second.songs.map { it.id })
        // 用户自己又加了一遍的留下，正在放的也留下
        val left = second.append(listOf(song("r3"))).stopHeartbeat()
        assertEquals(listOf("1", "2", "r1", "r3", "3", "4"), left.songs.map { it.id })
        assertEquals("r1", left.current?.id)
        assertTrue(!left.heartbeat && left.recommended.isEmpty())
    }

    @Test
    fun heartbeatSurvivesPickingAnotherSongOfTheSameListOnly() {
        val on = PlayQueue().replace(songs(4), 0).startHeartbeat().addRecommendations(listOf(song("r1")))
        assertTrue(on.replace(songs(4), 2).heartbeat)
        assertTrue(on.replace(songs(4), 2).songs.none { it.id == "r1" })
        assertTrue(!on.replace(songs(3), 0).heartbeat)
        val shuffled = on.shuffle()
        assertTrue(shuffled.shuffled && !shuffled.heartbeat && shuffled.songs.none { it.id == "r1" })
        assertTrue(shuffled.startHeartbeat().let { it.heartbeat && !it.shuffled })
    }

    @Test
    fun clearingWhatIsNextKeepsWhatWasPlayed() {
        val queue = PlayQueue().replace(songs(5), 2)
        val kept = queue.dropUpcoming()
        assertEquals(queue.ids().take(3), kept.ids())
        assertEquals(queue.current, kept.current)
        // 随机时要连还原用的顺序一起去掉，不然关掉随机又冒出来
        val shuffled = PlayQueue().replace(songs(5), 0).shuffle().dropUpcoming()
        assertEquals(1, shuffled.songs.size)
        assertEquals(listOf(shuffled.current!!.key), shuffled.naturalOrder)
    }

    /** 清空以后，私人漫游马上又补了歌 */
    @Test
    fun undoingAClearPutsTheOldSongsBeforeTheNewOnes() {
        val before = PlayQueue().replace(songs(5), 2)
        val refilled = before.dropUpcoming().append(listOf(song("8"), song("9")))
        assertEquals(listOf("1", "2", "3", "4", "5", "8", "9"), refilled.putBack(before).ids())
        assertEquals("3", refilled.putBack(before).current?.id)
        // 已经放到新补的那首了，去掉的要排在它后面，不然再也轮不到
        val moved = refilled.copy(index = 3)
        assertEquals(listOf("1", "2", "3", "8", "4", "5", "9"), moved.putBack(before).ids())
        assertEquals("8", moved.putBack(before).current?.id)
        // 又加回来过的不重复
        assertEquals(listOf("1", "2", "3", "4", "5"), before.dropUpcoming().append(listOf(song("5"))).putBack(before).ids())
        assertEquals(before, before.dropUpcoming().putBack(before))
        // 清空以后自己加回来的，撤销以后也不再算推荐的，关掉心动模式时要留下
        val heart = PlayQueue().replace(songs(2), 0).startHeartbeat().addRecommendations(listOf(song("8"), song("9")))
        val mine = heart.dropUpcoming().append(listOf(song("8"))).putBack(heart)
        assertEquals(heart.songs.map { it.id }.toSet(), mine.ids().toSet())
        assertEquals(setOf(song("9").key), mine.recommended)
        assertTrue("8" in mine.stopHeartbeat().ids())
    }

    /** 撤销只还回去掉的歌，清空以后才排的顺序不能动 */
    @Test
    fun undoingAClearKeepsAnOrderMadeAfterIt() {
        val before = PlayQueue(songs = songs(5), index = 2, shuffled = true, naturalOrder = songs(5).map { it.key })
        // 关掉随机，把留下的重新排过，再打开随机
        val sorted = before.dropUpcoming().unshuffle().move(2, 0).shuffle(Random(1)).putBack(before)
        assertEquals(listOf("3", "1", "2", "4", "5"), sorted.unshuffle().ids())
        // 又放了另一份有几首相同的
        val other = PlayQueue(shuffled = true).replace(listOf(song("5"), song("9"), song("4"), song("1")), 1, random = Random(1))
        assertEquals(other, other.putBack(before))
        // 没有重新排过的照旧回到原位
        assertEquals(listOf("1", "2", "3", "4", "5", "9"), before.dropUpcoming().append(listOf(song("9"))).putBack(before).unshuffle().ids())
    }

    @Test
    fun leavingARoomPicksUpWhereTheQueueCameFrom() {
        val before = five.copy(playlistId = 9).shuffle(Random(1))
        // 房间里删了一首、加了一首
        val room = PlayQueue(songs = before.songs.filter { it.id != "4" } + song("9"), index = 0, shuffled = true)
        val after = room.continuing(before)
        assertEquals(9, after.playlistId)
        assertEquals(listOf("1", "2", "3", "5", "9"), after.unshuffle().ids())
        // 在房间里才打开随机的，原来的顺序就是进去之前的
        assertEquals(listOf("1", "2", "3", "5", "9"), room.continuing(five).unshuffle().ids())
        // 换过一批歌就不是那张歌单了
        val other = PlayQueue(songs = listOf(song("1"), song("7"), song("8")), index = 1)
        assertEquals(other, other.continuing(before))
    }
}
