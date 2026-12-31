package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.app.RoamingStation
import moe.ouom.neriplayer.kmp.app.RoamingState
import moe.ouom.neriplayer.kmp.library.Dislike
import moe.ouom.neriplayer.kmp.library.DislikeRule
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlaybackOptions
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingModes

class RoamingStationTest {
    private class Setup(private val test: TestScope) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val now = { 1_790_000_000_000L + test.testScheduler.currentTime }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val player = PlayerController({ song, _ -> ResolvedStream(url = song.id, cacheKey = song.key) }, SilentJournal, dispatcher) { 0 }
        var served = 0
        var perCall = 3
        var asked = 0
        var problem: ErrorKind? = null

        /** 平台接下来给什么，不填就一直给新的 */
        var answer: (suspend () -> List<Song>)? = null
        val dislikes = Dislikes(Device("手机", now).context, scope)
        val station = RoamingStation(scope, player, PlaybackDislikes(dislikes, player, scope, now)) {
            delay(50)
            asked++
            problem?.let { throw NeriException(it, "roaming") }
            answer?.invoke() ?: List(perCall) { song((++served).toString()) }
        }
        var state = RoamingState()
        var list = emptyList<Dislike>()
        val queue: List<Song> get() = player.current.queue.songs

        init {
            station.observe { state = it }
            dislikes.observe { list = it }
        }

        suspend fun dislike(vararg songs: Song, skips: Int = 0) {
            for (song in songs) {
                dislikes.toggle(song)
                if (skips > 0) dislikes.apply(DislikeRule(isPermanent = false, skips = skips, days = 0), listOf("SONG|${song.key}"))
            }
            test.runCurrent()
        }

        /** 数据库在另一条线程上，要真的等一会儿 */
        suspend fun settle(done: () -> Boolean) {
            repeat(200) {
                test.runCurrent()
                if (done()) return
                withContext(Dispatchers.Default) { delay(5) }
            }
            assertTrue(done(), "等不到预期的状态")
        }
    }

    private object SilentJournal : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
    }

    private fun station(block: suspend TestScope.(Setup) -> Unit) = runTest {
        val setup = Setup(this)
        try {
            block(setup)
        } finally {
            // 不停下的话，断言失败后虚拟时钟会跟着重试一直往前走
            setup.scope.cancel()
        }
    }

    @Test
    fun theQueueIsRefilledBeforeItRunsOut() = station { setup ->
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        assertEquals("1", setup.player.current.song?.id)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(setup.queue.size - 1 - setup.player.current.queue.index > 2, "后面要留够歌")
        repeat(3) { setup.player.next() }
        advanceTimeBy(500)
        runCurrent()
        assertTrue(setup.queue.size - 1 - setup.player.current.queue.index > 2)
        assertEquals(setup.queue.size, setup.queue.distinctBy { it.key }.size)
        assertEquals(NeteaseRoamingModes.DEFAULT, setup.state.mode)
    }

    /** 等第一批歌的时候切了歌、拔了耳机或者进了房间，取回来就不能再响 */
    @Test
    fun aStationDoesNotStartOnceTheUserMovedOn() = station { setup ->
        setup.player.play(songs(3), 0, shuffle = false)
        setup.player.pause()
        val changes = mapOf<String, () -> Unit>(
            "本来就停着，拔了耳机" to { setup.player.onOutputDisconnected() },
            "切到队列里的下一首" to { setup.player.next() }
        )
        for ((what, change) in changes) {
            val starting = setup.scope.async { setup.station.start(NeteaseRoamingModes.DEFAULT) }
            runCurrent()
            assertTrue(setup.state.isStarting)
            change()
            starting.await()
            runCurrent()
            assertEquals(songs(3).map { it.key }, setup.queue.map { it.key }, what)
            assertEquals(null to false, setup.state.mode to setup.state.isStarting, what)
        }
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        assertEquals(NeteaseRoamingModes.DEFAULT, setup.state.mode)
    }

    /** 登录失效了就停下来；只是断网的，越问越少，换了一首马上再问 */
    @Test
    fun aStationThatCannotGoOnDoesNotKeepAsking() = station { setup ->
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        advanceTimeBy(500)
        runCurrent()
        setup.problem = ErrorKind.OFFLINE
        while (setup.queue.size - 1 - setup.player.current.queue.index > 2) setup.player.next()
        val before = setup.asked
        advanceTimeBy(30 * 60_000)
        runCurrent()
        assertTrue(setup.asked - before in 5..12, "半小时里问了 ${setup.asked - before} 次")
        assertEquals(NeteaseRoamingModes.DEFAULT, setup.state.mode)
        val waiting = setup.asked
        setup.player.next()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(waiting + 1, setup.asked, "换了一首就马上再试")

        setup.problem = ErrorKind.LOGIN_REQUIRED
        setup.player.next()
        advanceTimeBy(1_000)
        runCurrent()
        assertNull(setup.state.mode)
        val stopped = setup.asked
        advanceTimeBy(30 * 60_000)
        assertEquals(stopped, setup.asked)
    }

    @Test
    fun playingSomethingElseEndsRoaming() = station { setup ->
        setup.station.start(NeteaseRoamingModes.EXPLORE)
        advanceTimeBy(500)
        val other = List(4) { song("other$it") }
        setup.player.play(other, 0, shuffle = false)
        advanceTimeBy(500)
        runCurrent()
        assertNull(setup.state.mode)
        assertEquals(other, setup.queue, "不能往别人的队列里塞歌")
    }

    /** 断网时等着再试，这期间去放了别的，第一首的位置碰巧一样也要马上收起来 */
    @Test
    fun playingSomethingElseWhileWaitingEndsRoamingAtOnce() = station { setup ->
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        advanceTimeBy(500)
        runCurrent()
        setup.problem = ErrorKind.OFFLINE
        while (setup.queue.size - 1 - setup.player.current.queue.index > 2) setup.player.next()
        advanceTimeBy(1_000)
        runCurrent()
        setup.player.play(List(9) { song("other$it") }, setup.player.current.queue.index, shuffle = false)
        advanceTimeBy(500)
        runCurrent()
        assertNull(setup.state.mode)
    }

    @Test
    fun aChoiceMadeWhileLoadingWins() = station { setup ->
        val picked = listOf(song("picked"))
        val starting = setup.scope.async(start = CoroutineStart.UNDISPATCHED) { setup.station.start(NeteaseRoamingModes.DEFAULT) }
        advanceTimeBy(10)
        setup.player.play(picked, 0, shuffle = false)
        starting.await()
        runCurrent()
        assertEquals(picked, setup.queue)
        assertNull(setup.state.mode)
    }

    @Test
    fun aPauseWhileLoadingIsNotAnsweredWithMusic() = station { setup ->
        val own = listOf(song("own"))
        setup.player.play(own, 0, shuffle = false)
        val starting = setup.scope.async(start = CoroutineStart.UNDISPATCHED) { setup.station.start(NeteaseRoamingModes.DEFAULT) }
        advanceTimeBy(10)
        setup.player.pause()
        starting.await()
        runCurrent()
        assertEquals(own, setup.queue)
        assertFalse(setup.player.current.wantsToPlay)
        assertEquals(RoamingState(), setup.state)
    }

    @Test
    fun endingItWhileLoadingLeavesTheQueueAlone() = station { setup ->
        val own = listOf(song("own"))
        setup.player.play(own, 0, shuffle = false)
        val starting = setup.scope.async(start = CoroutineStart.UNDISPATCHED) { setup.station.start(NeteaseRoamingModes.DEFAULT) }
        advanceTimeBy(10)
        assertTrue(setup.state.isStarting)
        setup.station.stop()
        starting.await()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(own, setup.queue)
        assertEquals(RoamingState(), setup.state)
    }

    @Test
    fun theLastChoiceWins() = station { setup ->
        val first = setup.scope.async(start = CoroutineStart.UNDISPATCHED) { setup.station.start(NeteaseRoamingModes.DEFAULT) }
        advanceTimeBy(10)
        setup.station.start(NeteaseRoamingModes.EXPLORE)
        first.await()
        runCurrent()
        assertEquals(NeteaseRoamingModes.EXPLORE, setup.state.mode)
        assertEquals(false, setup.state.isStarting)
        assertEquals(setup.player.current.song, setup.queue.first())
    }

    @Test
    fun dislikedSongsNeverReachTheQueue() = station { setup ->
        setup.dislike(song("1"), song("5"))
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        assertEquals("2", setup.player.current.song?.id)
        advanceTimeBy(500)
        runCurrent()
        repeat(3) { setup.player.next() }
        advanceTimeBy(500)
        runCurrent()
        assertTrue(setup.queue.none { it.id == "1" || it.id == "5" })
        assertTrue(setup.queue.size > 5)
    }

    @Test
    fun withTheSwitchOffTheStationTakesEverySong() = station { setup ->
        setup.dislike(song("1"))
        setup.player.changeOptions(PlaybackOptions(skipsDisliked = false), reloadCurrent = false)
        runCurrent()
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        assertEquals("1", setup.player.current.song?.id)
    }

    /** 平台每次都给同一批，又都在名单里：说清楚原因，也不一直问 */
    @Test
    fun aStationWithOnlyDislikedSongsSaysSo() = station { setup ->
        setup.dislike(song("1"), song("2"), skips = 5)
        setup.answer = { listOf(song("1"), song("2")) }
        val error = assertFailsWith<NeriException> { setup.station.start(NeteaseRoamingModes.DEFAULT) }
        assertEquals(ErrorKind.DISLIKED, error.kind)
        assertEquals(2, setup.asked)
        assertTrue(setup.queue.isEmpty())
        runCurrent()
        assertEquals(RoamingState(), setup.state)
        setup.settle { setup.list.all { it.skipped == 1 } }

        setup.answer = { emptyList() }
        assertEquals(ErrorKind.UNAVAILABLE, assertFailsWith<NeriException> { setup.station.start(NeteaseRoamingModes.DEFAULT) }.kind)
    }

    /** 补来的歌全被拦下时等着，不定时重问：每问一次都算跳过一次，次数会自己用光 */
    @Test
    fun aRefillOfDislikedSongsWaitsForTheNextSongOrForOneToBeFreed() = station { setup ->
        val held = listOf(song("a"), song("b"))
        // 次数给够，跳满了会自己放出来
        setup.dislike(*held.toTypedArray(), skips = 20)
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        setup.answer = { held }
        runCurrent()
        advanceTimeBy(500)
        val asked = setup.asked
        advanceTimeBy(30 * 60_000)
        runCurrent()
        assertEquals(asked, setup.asked)
        assertEquals(0, setup.state.shortages)
        setup.settle { setup.list.all { it.skipped == 1 } }

        setup.player.next()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(asked + 2, setup.asked, "换了一首就再问")
        setup.player.next()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, setup.state.shortages, "放到最后一首才提示")
        setup.settle { setup.list.all { it.skipped == 3 } }

        setup.dislikes.remove(listOf("SONG|netease:a"))
        advanceTimeBy(500)
        runCurrent()
        assertTrue(setup.queue.any { it.id == "a" }, "放出来的马上就能接上")
        assertTrue(setup.queue.none { it.id == "b" })
    }

    /** 删掉前面的歌，正在放的没换，不再问；删掉正在放的，接上来的那首位置没变，要再问 */
    @Test
    fun whileWaitingOnlyAnotherSongAsksAgain() = station { setup ->
        setup.dislike(song("a"), skips = 20)
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        setup.answer = { listOf(song("a")) }
        setup.player.next()
        advanceTimeBy(500)
        runCurrent()
        val asked = setup.asked
        setup.player.removeItem("netease:1")
        advanceTimeBy(500)
        runCurrent()
        assertEquals("2", setup.player.current.song?.id)
        assertEquals(asked, setup.asked)

        setup.player.removeItem("netease:2")
        advanceTimeBy(500)
        runCurrent()
        assertEquals("3", setup.player.current.song?.id)
        assertEquals(asked + 2, setup.asked)
    }

    /** 等着的时候把后面的也标了，放完这首就停，同样要说一声 */
    @Test
    fun beingLeftWithTheLastSongWhileWaitingIsAnnounced() = station { setup ->
        setup.dislike(song("a"), skips = 20)
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        setup.answer = { listOf(song("a")) }
        advanceTimeBy(500)
        runCurrent()
        val asked = setup.asked
        assertEquals(0, setup.state.shortages)
        setup.dislike(song("2"), song("3"))
        setup.settle { setup.state.shortages > 0 }
        assertEquals(1, setup.state.shortages)
        assertEquals(asked, setup.asked)
    }

    /** 一批要取好几次，前面取到的，等后面的时候又被标成了不喜欢 */
    @Test
    fun aSongMarkedBeforeTheBatchIsFullIsLeftOut() = station { setup ->
        var next = 0
        setup.answer = {
            if (++next == 3) {
                setup.dislikes.toggle(song("2"))
                delay(1)
            }
            listOf(song(next.toString()))
        }
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        setup.settle { setup.queue.size > 1 }
        assertEquals(listOf("1", "3", "4", "5"), setup.queue.take(4).map { it.id })
    }

    /** 断网之前取到的照样接上，这时也要按最新的名单筛 */
    @Test
    fun songsFetchedBeforeTheNetworkFailedStillArrive() = station { setup ->
        setup.dislike(song("5"))
        setup.answer = {
            if (setup.asked == 3) {
                setup.dislikes.toggle(song("4"))
                delay(1)
                throw NeriException(ErrorKind.OFFLINE, "roaming")
            }
            List(3) { song((++setup.served).toString()) }
        }
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        setup.settle { setup.queue.size > 3 }
        assertEquals(listOf("1", "2", "3", "6"), setup.queue.map { it.id })
    }

    /** 取到的全被拦着，再去取时用户放出来一首，这时断网了也能放它 */
    @Test
    fun aSongFreedBeforeTheNetworkFailedStarts() = station { setup ->
        setup.dislike(*songs(3).toTypedArray())
        setup.answer = {
            if (setup.asked == 2) {
                setup.dislikes.toggle(song("2"))
                delay(1)
                throw NeriException(ErrorKind.OFFLINE, "roaming")
            }
            songs(3)
        }
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        assertEquals(listOf("2"), setup.queue.map { it.id })
    }

    /** 断网以后隔一阵才重试，这时放出来一首，要马上再取 */
    @Test
    fun aSongFreedWhileOfflineAsksAgainAtOnce() = station { setup ->
        setup.dislike(song("4"))
        setup.answer = {
            when {
                setup.asked == 1 -> songs(3)
                setup.asked == 2 || setup.list.isEmpty() -> listOf(song("4"))
                else -> throw NeriException(ErrorKind.OFFLINE, "roaming")
            }
        }
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(3, setup.asked)
        // 等数据库时虚拟时钟会自己往前走，碰上下一次重试就看不出来了，所以占住线程等
        runBlocking { setup.dislikes.toggle(song("4")) }
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf("1", "2", "3", "4"), setup.queue.map { it.id })
    }

    /** 取歌的时候用户去放了别的，这一批没有用上，不能算跳过，全被拦下也不用再说 */
    @Test
    fun aBatchThatIsThrownAwayCountsNothing() = station { setup ->
        setup.dislike(song("1"), skips = 5)
        setup.answer = { listOf(song("1")) }
        val starting = setup.scope.async(start = CoroutineStart.UNDISPATCHED) { setup.station.start(NeteaseRoamingModes.DEFAULT) }
        advanceTimeBy(10)
        setup.player.play(listOf(song("picked")), 0, shuffle = false)
        starting.await()
        repeat(10) {
            runCurrent()
            withContext(Dispatchers.Default) { delay(5) }
        }
        runCurrent()
        assertEquals(0, setup.list.single().skipped)
    }

    @Test
    fun songsMarkedInTheQueueAreRefilledToo() = station { setup ->
        setup.station.start(NeteaseRoamingModes.DEFAULT)
        advanceTimeBy(500)
        runCurrent()
        val before = setup.queue
        setup.dislike(*before.drop(1).toTypedArray())
        advanceTimeBy(500)
        runCurrent()
        assertTrue(setup.queue.size > before.size)
        assertTrue(setup.player.remainingIn(setup.player.current.queue) > 2)
    }
}
