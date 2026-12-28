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
        val station = RoamingStation(scope, player) {
            delay(50)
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
