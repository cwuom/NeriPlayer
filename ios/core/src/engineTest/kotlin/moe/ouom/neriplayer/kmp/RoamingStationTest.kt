package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.app.RoamingStation
import moe.ouom.neriplayer.kmp.app.RoamingState
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingModes

class RoamingStationTest {
    private class Setup(test: TestScope) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val player = PlayerController({ song, _ -> ResolvedStream(url = song.id, cacheKey = song.key) }, SilentJournal, dispatcher) { 0 }
        var served = 0
        var perCall = 3
        var asked = 0
        var problem: ErrorKind? = null
        val station = RoamingStation(scope, player) {
            delay(50)
            asked++
            problem?.let { throw NeriException(it, "roaming") }
            List(perCall) { song((++served).toString()) }
        }
        var state = RoamingState()
        val queue: List<Song> get() = player.current.queue.songs

        init {
            station.observe { state = it }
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
        block(setup)
        setup.scope.cancel()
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
}
