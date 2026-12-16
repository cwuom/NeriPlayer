package moe.ouom.neriplayer.core.roaming

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingModes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NeteaseRoamingStationTest {

    private val mode = NeteaseRoamingModes.byId("NIGHT_EMO")!!

    @Test
    fun `start plays the first batch right away and tops the queue up behind it`() = runTest {
        val env = StationEnv(this)

        env.station.start(mode)
        assertTrue("取第一批歌期间应处于 starting", env.station.state.value.starting)
        runCurrent()

        // 第一批 3 首到手就开播；此时后面只剩 2 首，电台随即补了第二批
        assertEquals(listOf(3), env.port.playedBatchSizes)
        assertEquals(2, env.fetchCount)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), env.port.queue.value.map { it.id })
        assertEquals(1, env.port.suspendCount)
        assertEquals(mode, env.station.state.value.mode)
        assertFalse(env.station.state.value.starting)
    }

    @Test
    fun `accounts that get one song per request still end up with songs queued ahead`() = runTest {
        var nextId = 1L
        val env = StationEnv(this, batches = { listOf(song(nextId++)) })

        env.station.start(mode)
        runCurrent()

        assertEquals(listOf(1), env.port.playedBatchSizes)
        assertEquals(listOf(1L, 2L, 3L, 4L), env.port.queue.value.map { it.id })
    }

    @Test
    fun `queue is refilled when only a couple of songs remain`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()

        env.port.moveTo(index = 2)
        runCurrent()
        assertEquals("后面还剩 3 首时不该补歌", 6, env.port.queue.value.size)

        env.port.moveTo(index = 3)
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L), env.port.queue.value.map { it.id })
    }

    @Test
    fun `songs the station already queued are not added twice`() = runTest {
        val env = StationEnv(this, batches = { listOf(song(1), song(2), song(3)) })

        env.station.start(mode)
        runCurrent()

        assertEquals(listOf(1L, 2L, 3L), env.port.queue.value.map { it.id })
        // 开播取一次，之后补歌试满一轮都拿不到新歌就停手，不会一直打接口
        assertEquals(1 + ROAMING_MAX_FETCH_ROUNDS, env.fetchCount)
    }

    @Test
    fun `an empty station reports the failure and goes idle`() = runTest {
        val env = StationEnv(this, batches = { emptyList() })

        env.station.start(mode)
        runCurrent()

        assertEquals(listOf(NeteaseRoamingFailure.EMPTY), env.failures)
        assertNull(env.station.state.value.mode)
        assertEquals(0, env.port.suspendCount)
        assertTrue(env.port.queue.value.isEmpty())
    }

    @Test
    fun `a failed first fetch reports the failure without touching playback`() = runTest {
        val env = StationEnv(this, batches = { throw IOException("offline") })

        env.station.start(mode)
        runCurrent()

        assertEquals(listOf(NeteaseRoamingFailure.START_FAILED), env.failures)
        assertNull(env.station.state.value.mode)
        assertEquals(0, env.port.suspendCount)
    }

    @Test
    fun `playing something else ends the station instead of appending to it`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()
        val fetchesWhilePlaying = env.fetchCount

        val other = listOf(song(101), song(102))
        env.port.queue.value = other
        env.port.currentSong.value = other.first()
        runCurrent()

        assertNull(env.station.state.value.mode)
        assertEquals(other, env.port.queue.value)
        assertEquals(fetchesWhilePlaying, env.fetchCount)
    }

    @Test
    fun `a playlist started while the first batch loads is left alone`() = runTest {
        val env = StationEnv(this)
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.station.start(mode)
        runCurrent()

        val other = env.port.replaceQueue(song(101), song(102))
        gate.complete(Unit)
        runCurrent()

        assertTrue("迟到的第一批歌不该盖掉用户刚选的歌单", env.port.playedBatchSizes.isEmpty())
        assertEquals(other, env.port.queue.value)
        assertEquals(NeteaseRoamingState(), env.station.state.value)
        assertTrue(env.failures.isEmpty())
    }

    @Test
    fun `a playlist started while a refill loads does not receive the refill`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.port.moveTo(index = 3)
        runCurrent()

        val other = env.port.replaceQueue(song(101), song(102))
        gate.complete(Unit)
        runCurrent()

        assertEquals(other, env.port.queue.value)
        assertNull(env.station.state.value.mode)
    }

    @Test
    fun `a refill dropped because the queue changed can be fetched again`() = runTest {
        var calls = 0
        val env = StationEnv(this, batches = {
            when (++calls) {
                1 -> listOf(song(1), song(2), song(3))
                2 -> listOf(song(4), song(5), song(6))
                else -> listOf(song(7), song(8), song(9))
            }
        })
        env.station.start(mode)
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.port.moveTo(index = 3)
        runCurrent()

        // 用户只是手动加了一首：这批作废，但电台还在
        env.port.queue.value = env.port.queue.value + song(101)
        gate.complete(Unit)
        env.beforeFetchReturns = null
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L, 101L), env.port.queue.value.map { it.id })
        assertEquals(mode, env.station.state.value.mode)

        env.port.moveTo(index = 4)
        runCurrent()
        assertEquals(
            "作废的那批没进过队列，不能被当成放过的歌滤掉",
            listOf(1L, 2L, 3L, 4L, 5L, 6L, 101L, 7L, 8L, 9L),
            env.port.queue.value.map { it.id }
        )
    }

    @Test
    fun `signing out while a refill loads discards it and ends the station`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.port.moveTo(index = 3)
        runCurrent()

        env.port.account = null
        gate.complete(Unit)
        env.beforeFetchReturns = null
        runCurrent()
        assertEquals("上一个账号的推荐不能进队列", 6, env.port.queue.value.size)
        assertNull(env.station.state.value.mode)
        val fetchesAfterSignOut = env.fetchCount

        env.port.moveTo(index = 4)
        runCurrent()
        assertEquals(fetchesAfterSignOut, env.fetchCount)
    }

    @Test
    fun `a start held behind a confirmation prompt becomes a station once confirmed`() = runTest {
        val env = StationEnv(this)
        env.port.holdPlayForConfirmation = true
        env.station.start(mode)
        runCurrent()

        advanceTimeBy(60_000)
        runCurrent()
        assertTrue("用户还没答复确认弹窗，电台不能先放弃", env.station.state.value.starting)
        assertEquals("还没开播就不该动播放模式", 0, env.port.suspendCount)

        env.port.answerConfirmation(confirmed = true)
        runCurrent()
        assertEquals(mode, env.station.state.value.mode)
        assertEquals(1, env.port.suspendCount)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), env.port.queue.value.map { it.id })
    }

    @Test
    fun `declining the confirmation prompt ends the start without touching playback modes`() = runTest {
        val env = StationEnv(this)
        env.port.holdPlayForConfirmation = true
        env.station.start(mode)
        runCurrent()

        env.port.answerConfirmation(confirmed = false)
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(NeteaseRoamingState(), env.station.state.value)
        assertTrue(env.port.queue.value.isEmpty())
        assertEquals(0, env.port.suspendCount)
        assertEquals(0, env.port.restoreCount)
    }

    @Test
    fun `playback modes are given back once the station ends, not on every scene change`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()

        env.station.start(NeteaseRoamingModes.byId("RELAX")!!)
        runCurrent()
        assertEquals("换场景时电台没结束，不该把随机播放还回去又关掉", 0, env.port.restoreCount)

        env.station.stop()
        assertEquals(1, env.port.restoreCount)
    }

    @Test
    fun `a few manually queued songs do not end the station`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()

        env.port.queue.value = env.port.queue.value + listOf(song(101), song(102))
        runCurrent()

        assertEquals(mode, env.station.state.value.mode)
    }

    @Test
    fun `a failed refill waits for the next song before trying again`() = runTest {
        var failing = false
        var nextId = 1L
        val env = StationEnv(this, batches = {
            if (failing) throw IOException("offline")
            List(3) { song(nextId++) }
        })
        env.station.start(mode)
        runCurrent()

        failing = true
        env.port.moveTo(index = 3)
        runCurrent()
        val fetchesAfterFailure = env.fetchCount
        // 同一首歌上队列再怎么变也不重试
        env.port.queue.value = env.port.queue.value.toList()
        runCurrent()
        assertEquals(fetchesAfterFailure, env.fetchCount)
        assertEquals(mode, env.station.state.value.mode)

        failing = false
        env.port.moveTo(index = 4)
        runCurrent()
        assertEquals(9, env.port.queue.value.size)
    }

    @Test
    fun `stop goes idle and no longer refills`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()
        val fetchesBeforeStop = env.fetchCount

        env.station.stop()
        env.port.moveTo(index = 5)
        runCurrent()

        assertNull(env.station.state.value.mode)
        assertEquals(fetchesBeforeStop, env.fetchCount)
        assertEquals(6, env.port.queue.value.size)
    }

    @Test
    fun `switching mode starts a fresh station`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()

        val relax = NeteaseRoamingModes.byId("RELAX")!!
        env.station.start(relax)
        runCurrent()

        assertEquals(relax, env.station.state.value.mode)
        assertEquals(listOf(7L, 8L, 9L, 10L, 11L, 12L), env.port.queue.value.map { it.id })
        assertEquals(relax, env.requestedModes.last())
    }

    private class StationEnv(
        scope: TestScope,
        batches: (() -> List<SongItem>)? = null
    ) {
        val port = FakeRoamingPort()
        val failures = ArrayList<NeteaseRoamingFailure>()
        val requestedModes = ArrayList<Any>()
        var fetchCount = 0

        /** 每次取歌返回前先等它，用来模拟还在路上的请求 */
        var beforeFetchReturns: (suspend () -> Unit)? = null
        private var nextId = 1L
        val station = NeteaseRoamingStation(
            scope = scope.backgroundScope,
            port = port,
            fetchBatch = { requested ->
                fetchCount++
                requestedModes += requested
                val batch = batches?.invoke() ?: List(3) { song(nextId++) }
                beforeFetchReturns?.invoke()
                batch
            },
            onFailure = { failure, _ -> failures += failure }
        )
    }

    private class FakeRoamingPort : RoamingPlayerPort {
        override val queue = MutableStateFlow<List<SongItem>>(emptyList())
        override val currentSong = MutableStateFlow<SongItem?>(null)
        override val pendingStartConfirmation = MutableStateFlow<Any?>(null)
        var account: String? = "account-a"
        val playedBatchSizes = ArrayList<Int>()
        var suspendCount = 0
        var restoreCount = 0

        /** 为 true 时 play() 先不动队列，像播放器弹出确认框那样把开播压住 */
        var holdPlayForConfirmation = false
        private var heldSongs: List<SongItem>? = null

        override fun accountKey(): String? = account

        override fun suspendConflictingModes(): () -> Unit {
            suspendCount++
            return { restoreCount++ }
        }

        override fun play(songs: List<SongItem>) {
            if (holdPlayForConfirmation) {
                heldSongs = songs
                pendingStartConfirmation.value = Any()
                return
            }
            playedBatchSizes += songs.size
            queue.value = songs
            currentSong.value = songs.firstOrNull()
        }

        override fun append(songs: List<SongItem>) {
            queue.value = queue.value + songs
        }

        fun answerConfirmation(confirmed: Boolean) {
            val songs = heldSongs
            heldSongs = null
            holdPlayForConfirmation = false
            if (confirmed && songs != null) play(songs)
            pendingStartConfirmation.value = null
        }

        fun moveTo(index: Int) {
            currentSong.value = queue.value[index]
        }

        fun replaceQueue(vararg songs: SongItem): List<SongItem> {
            val replacement = songs.toList()
            queue.value = replacement
            currentSong.value = replacement.first()
            return replacement
        }
    }
}

private fun song(id: Long) = SongItem(
    id = id,
    name = "Track $id",
    artist = "Artist",
    album = "Album",
    albumId = 1,
    durationMs = 180_000,
    coverUrl = null
)
