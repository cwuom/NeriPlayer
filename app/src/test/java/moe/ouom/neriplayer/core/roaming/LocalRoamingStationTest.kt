package moe.ouom.neriplayer.core.roaming

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalRoamingStationTest {
    private val sad = RoamingChoice(feeling = RoamingFeeling.SAD)
    private val happy = RoamingChoice(feeling = RoamingFeeling.HAPPY)
    private var library = mapOf(sad to songs(1..35), happy to songs(101..103))
    private val failures = ArrayList<NeteaseRoamingFailure>()
    private val port = Port()

    private class Port : RoamingPlayerPort {
        override val queue = MutableStateFlow<List<SongItem>>(emptyList())
        override val currentSong = MutableStateFlow<SongItem?>(null)
        override val pendingStartConfirmation = MutableStateFlow<Any?>(null)
        var account: String? = "me"
        override fun accountKey(): String? = account
        override fun turnOffHeartbeat() = Unit
        override fun append(songs: List<SongItem>): Boolean {
            queue.value += songs
            return true
        }

        override fun play(songs: List<SongItem>) {
            queue.value = songs
            currentSong.value = songs.first()
        }

        val ids: List<Long> get() = queue.value.map { it.id }

        fun moveToLast() {
            currentSong.value = queue.value.last()
        }
    }

    private fun songs(ids: IntRange) = ids.map { SongItem(it.toLong(), "song $it", "", "", 0, 0, null) }

    private fun TestScope.station() =
        localRoamingStation(backgroundScope, port, { library.getValue(it) }) { failure, _ -> failures += failure }

    @Test
    fun `ten songs are queued at a time until the library runs out`() = runTest {
        val station = station()
        station.start(sad)
        runCurrent()
        assertEquals((1L..10L).toList(), port.ids)

        for (expected in listOf(20, 30, 35, 35)) {
            port.moveToLast()
            runCurrent()
            assertEquals(expected, port.queue.value.size)
        }
        assertEquals("no song comes twice", 35, port.ids.toSet().size)
        assertEquals(sad, station.state.value.mode)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `signing in or out of a platform does not end it`() = runTest {
        val station = station()
        station.start(sad)
        runCurrent()
        port.account = null
        port.moveToLast()
        runCurrent()
        assertEquals(20, port.queue.value.size)
        assertEquals(sad, station.state.value.mode)
    }

    @Test
    fun `another mood replaces the queue`() = runTest {
        val station = station()
        station.start(sad)
        runCurrent()
        station.start(happy)
        runCurrent()
        assertEquals(listOf(101L, 102L, 103L), port.ids)
        assertEquals(happy, station.state.value.mode)
    }

    /** 漫游里的歌单又被整个拿来播放：队列里仍然大半是它放过的歌 */
    @Test
    fun `a playlist of the same songs is not followed by its own songs again`() = runTest {
        val station = station()
        station.start(sad)
        runCurrent()
        port.play(songs(1..15))
        runCurrent()
        port.moveToLast()
        runCurrent()
        assertEquals("only songs that are not in the queue yet", 25, port.ids.toSet().size)
        assertEquals(25, port.ids.size)
    }

    @Test
    fun `tapping several kinds changes the songs once`() = runTest {
        val folk = sad.copy(kinds = setOf(RoamingKind.Genre("民谣")))
        val folkAndPiano = sad.copy(kinds = folk.kinds + RoamingKind.Instrumental)
        library = library + mapOf(folk to songs(201..203), folkAndPiano to songs(301..303))
        val station = station()
        val follower = LocalRoamingFollower(backgroundScope, station)
        follower.follow(sad, folk)
        advanceTimeBy(5_000)
        assertNull("only a running one follows", station.state.value.mode)

        station.start(sad)
        runCurrent()
        follower.follow(sad, folk)
        advanceTimeBy(500)
        follower.follow(folk, folkAndPiano)
        advanceTimeBy(500)
        assertEquals("still waiting for the next tap", sad, station.state.value.mode)
        advanceTimeBy(500)
        assertEquals(folkAndPiano, station.state.value.mode)
        assertEquals(listOf(301L, 302L, 303L), port.ids)

        // 点上又取消，歌不变
        follower.follow(folkAndPiano, folk)
        follower.follow(folk, folkAndPiano)
        advanceTimeBy(2_000)
        assertEquals(listOf(301L, 302L, 303L), port.ids)

        follower.follow(folkAndPiano, folk)
        station.stop()
        advanceTimeBy(2_000)
        assertNull("it was stopped meanwhile", station.state.value.mode)
    }

    @Test
    fun `another mood is followed at once`() = runTest {
        val station = station()
        station.start(sad)
        runCurrent()
        LocalRoamingFollower(backgroundScope, station).follow(sad, happy)
        runCurrent()
        assertEquals(happy, station.state.value.mode)
    }

    @Test
    fun `a choice without songs leaves the music alone`() = runTest {
        library = library + (happy to emptyList())
        val station = station()
        station.start(sad)
        runCurrent()
        val before = port.ids
        station.start(happy)
        runCurrent()
        assertEquals(listOf(NeteaseRoamingFailure.EMPTY), failures)
        assertEquals(before, port.ids)
        assertEquals("the one that plays goes on", sad, station.state.value.mode)
        station.stop()
        assertNull(station.state.value.mode)
    }
}
