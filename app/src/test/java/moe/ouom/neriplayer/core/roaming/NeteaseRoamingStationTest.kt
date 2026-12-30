package moe.ouom.neriplayer.core.roaming

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.QueueRepeatMode
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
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
        assertEquals(1, env.port.heartbeatOffCount)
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
        assertEquals(0, env.port.heartbeatOffCount)
        assertTrue(env.port.queue.value.isEmpty())
    }

    @Test
    fun `songs on the disliked list never reach the queue`() = runTest {
        val rule = disliked(song(2), count = 3)
        val env = StationEnv(this)
        val list = env.dislike(rule)

        env.station.start(mode)
        runCurrent()

        assertEquals(listOf(1L, 3L, 4L, 5L, 6L), env.port.queue.value.map { it.id })
        assertEquals("one batch spends one skip", listOf(setOf(rule.revision)), list.rejected)
    }

    @Test
    fun `a station with nothing but disliked songs says so after the usual number of requests`() = runTest {
        val rule = disliked(song(1), count = 3)
        var calls = 0L
        val env = StationEnv(this, batches = { listOf(song(1), song(100 + calls++)) })
        val list = env.dislike(rule, *Array(9) { disliked(song(100L + it)) })

        env.station.start(mode)
        runCurrent()

        assertEquals(listOf(NeteaseRoamingFailure.ALL_DISLIKED), env.failures)
        assertEquals(ROAMING_MAX_FETCH_ROUNDS, env.fetchCount)
        assertNull(env.station.state.value.mode)
        assertTrue(env.port.queue.value.isEmpty())
        assertEquals("the same song came back every time but was skipped once", listOf(setOf(rule.revision)), list.rejected)
    }

    @Test
    fun `a source that keeps giving the same disliked songs is not asked over and over`() = runTest {
        var turn = 0
        val env = StationEnv(this, batches = { listOf(song(1), song(2)).let { if (turn++ % 2 == 0) it else it.reversed() } })
        env.dislike(disliked(song(1)), disliked(song(2)))

        env.station.start(mode)
        runCurrent()

        assertEquals(2, env.fetchCount)
        assertEquals(listOf(NeteaseRoamingFailure.ALL_DISLIKED), env.failures)
    }

    @Test
    fun `the last song gets more behind it as soon as the list lets some through`() = runTest {
        var calls = 0
        val env = StationEnv(this, batches = { if (++calls == 1) listOf(song(1)) else listOf(song(9)) })
        val rule = disliked(song(9), count = 5)
        val list = env.dislike(rule)
        env.station.start(mode)
        runCurrent()
        assertEquals(listOf(1L), env.port.queue.value.map { it.id })
        assertEquals("nothing follows, so the user is told why", listOf(NeteaseRoamingFailure.ALL_DISLIKED), env.failures)
        val asked = env.fetchCount

        list.entries.value += disliked(song(77))
        runCurrent()
        assertEquals("one more on the list helps nobody", asked, env.fetchCount)
        list.entries.value = emptyList()
        runCurrent()

        assertEquals(listOf(1L, 9L), env.port.queue.value.map { it.id })
        assertEquals(1, env.failures.size)
    }

    @Test
    fun `a rule that ends while a batch is on its way lets the batch through`() = runTest {
        val env = StationEnv(this)
        val list = env.dislike(disliked(song(2)))
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.station.start(mode)
        runCurrent()

        list.entries.value = emptyList()
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(1L, 2L, 3L), env.port.queue.value.take(3).map { it.id })
    }

    @Test
    fun `nothing more is asked for once another playlist plays`() = runTest {
        val env = StationEnv(this, batches = { listOf(song(1)) })
        env.dislike(disliked(song(1)))
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.station.start(mode)
        runCurrent()

        env.port.replaceQueue(song(101), song(102))
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, env.fetchCount)
        assertTrue("nobody waits for that station any more", env.failures.isEmpty())
    }

    @Test
    fun `songs that played already do not hide that the rest is always the same`() = runTest {
        val played = listOf(song(1), song(2), song(3), song(4))
        var calls = 0
        val env = StationEnv(this, batches = { if (calls++ == 0) played else listOf(played[calls % 4], song(9)) })
        env.dislike(disliked(song(9)))
        env.station.start(mode)
        runCurrent()
        env.port.moveTo(index = 1)
        runCurrent()
        assertEquals("the same disliked song twice is enough", 3, env.fetchCount)
    }

    @Test
    fun `batches with nothing new do not end the search early`() = runTest {
        val batches = ArrayDeque(listOf(1L, 9L, 1L, 1L, 10L).map { listOf(song(it), song(it)) })
        val env = StationEnv(this, batches = { batches.removeFirstOrNull().orEmpty() })
        env.dislike(disliked(song(9)))
        env.station.start(mode)
        runCurrent()
        assertEquals(listOf(1L, 10L), env.port.queue.value.map { it.id })
    }

    @Test
    fun `a request that fails after another playlist started is nobody's business`() = runTest {
        val env = StationEnv(this)
        env.beforeFetchReturns = {
            env.port.replaceQueue(song(101), song(102))
            throw IOException("offline")
        }
        env.station.start(mode)
        runCurrent()
        assertTrue(env.failures.isEmpty())
    }

    @Test
    fun `nothing more is asked for in the name of another account`() = runTest {
        val env = StationEnv(this, batches = { listOf(song(1)) })
        env.dislike(disliked(song(1)))
        env.beforeFetchReturns = { env.port.account = "account-b" }
        env.station.start(mode)
        runCurrent()

        assertEquals(1, env.fetchCount)
        assertTrue(env.failures.isEmpty())
    }

    @Test
    fun `a song disliked while its batch is on the way can still come back later`() = runTest {
        var calls = 0
        val env = StationEnv(this, batches = { if (++calls == 1) listOf(song(1)) else listOf(song(9)) })
        val list = env.dislike()
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { if (calls > 1) gate.await() }
        env.station.start(mode)
        runCurrent()
        list.entries.value = listOf(disliked(song(9)), disliked(song(77)))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(1L), env.port.queue.value.map { it.id })
        val asked = env.fetchCount

        list.entries.value = listOf(disliked(song(9)))
        runCurrent()
        assertEquals("the other song was not what kept the batch away", asked, env.fetchCount)
        list.entries.value = emptyList()
        runCurrent()
        assertEquals(listOf(1L, 9L), env.port.queue.value.map { it.id })
    }

    @Test
    fun `songs that did not get into the queue spend no skips`() = runTest {
        var calls = 0
        val rule = disliked(song(9), count = 5)
        val env = StationEnv(this, batches = { if (++calls == 1) listOf(song(1)) else listOf(song(9), song(10L + calls)) })
        val list = env.dislike(rule)
        env.port.ignoreAppend = true
        env.station.start(mode)
        runCurrent()
        assertEquals(listOf(1L), env.port.queue.value.map { it.id })
        assertTrue(list.rejected.isEmpty())

        env.port.ignoreAppend = false
        calls = 1
        list.entries.value = listOf(rule, disliked(song(77)))
        runCurrent()
        assertEquals("they were not played, so they may come again", listOf(1L, 12L), env.port.queue.value.take(2).map { it.id })
    }

    @Test
    fun `a refill with nothing but disliked songs waits for the next song`() = runTest {
        var calls = 0
        val env = StationEnv(this, batches = {
            if (++calls == 1) List(4) { song(it + 1L) } else listOf(song(9))
        })
        env.dislike(disliked(song(9), count = 5))
        env.station.start(mode)
        runCurrent()
        assertEquals(1, env.fetchCount)

        env.port.moveTo(index = 1)
        runCurrent()
        assertEquals("the skip count moved, but that alone must not ask again", 3, env.fetchCount)
        env.port.moveTo(index = 2)
        runCurrent()
        assertEquals(5, env.fetchCount)
        assertEquals(mode, env.station.state.value.mode)
    }

    @Test
    fun `disliking what comes next fetches more right away`() = runTest {
        val env = StationEnv(this)
        val list = env.dislike()
        env.station.start(mode)
        runCurrent()
        assertEquals(6, env.port.queue.value.size)

        list.entries.value = listOf(disliked(song(3)), disliked(song(4)), disliked(song(5)))
        runCurrent()

        assertEquals("only two songs were left to play", listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L), env.port.queue.value.map { it.id })
    }

    @Test
    fun `a batch that was thrown away spends no skips`() = runTest {
        val rule = disliked(song(2), count = 3)
        val env = StationEnv(this)
        val list = env.dislike(rule)
        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.station.start(mode)
        runCurrent()

        env.port.replaceQueue(song(101), song(102))
        gate.complete(Unit)
        runCurrent()

        assertTrue(list.rejected.isEmpty())
    }

    @Test
    fun `a failed first fetch reports the failure without touching playback`() = runTest {
        val env = StationEnv(this, batches = { throw IOException("offline") })

        env.station.start(mode)
        runCurrent()

        assertEquals(listOf(NeteaseRoamingFailure.START_FAILED), env.failures)
        assertNull(env.station.state.value.mode)
        assertEquals(0, env.port.heartbeatOffCount)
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
        assertEquals("还没开播就不该动播放模式", 0, env.port.heartbeatOffCount)

        env.port.answerConfirmation(confirmed = true)
        runCurrent()
        assertEquals(mode, env.station.state.value.mode)
        assertEquals(1, env.port.heartbeatOffCount)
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
        assertEquals(0, env.port.heartbeatOffCount)
        assertTrue("用户自己选了不播，不用再提示失败", env.failures.isEmpty())
    }

    @Test
    fun `a start the player never picks up is reported`() = runTest {
        val env = StationEnv(this)
        env.port.ignorePlay = true
        env.station.start(mode)
        runCurrent()
        assertTrue(env.station.state.value.starting)

        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(listOf(NeteaseRoamingFailure.NOT_PLAYED), env.failures)
        assertEquals(NeteaseRoamingState(), env.station.state.value)
        assertEquals(0, env.port.heartbeatOffCount)
    }

    @Test
    fun `a scene that fails to start leaves the running one topping up its queue`() = runTest {
        var failing = false
        var nextId = 1L
        val env = StationEnv(this, batches = {
            if (failing) throw IOException("offline")
            List(3) { song(nextId++) }
        })
        env.station.start(mode)
        runCurrent()

        failing = true
        env.station.start(NeteaseRoamingModes.byId("RELAX")!!)
        runCurrent()
        assertEquals(listOf(NeteaseRoamingFailure.START_FAILED), env.failures)
        assertEquals("新场景没开起来，界面得回到还在放的旧场景", NeteaseRoamingState(mode), env.station.state.value)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), env.port.queue.value.map { it.id })

        failing = false
        env.port.moveTo(index = 3)
        runCurrent()
        assertEquals(9, env.port.queue.value.size)
        assertEquals(mode, env.requestedModes.last())
    }

    @Test
    fun `a scene that fails to start does not make the running one count the same songs again`() = runTest {
        var calls = 0
        val env = StationEnv(this, batches = { if (calls++ == 0) listOf(song(1)) else listOf(song(9)) })
        val list = env.dislike(disliked(song(9), count = 5))
        env.station.start(mode)
        runCurrent()
        assertEquals(1, list.rejected.size)

        val asked = env.fetchCount
        env.beforeFetchReturns = { throw IOException("offline") }
        env.station.start(NeteaseRoamingModes.byId("RELAX")!!)
        runCurrent()
        assertEquals(NeteaseRoamingState(mode), env.station.state.value)
        assertEquals("only the new scene asked", asked + 1, env.fetchCount)
        assertEquals(1, list.rejected.size)
    }

    @Test
    fun `a scene that fails to start does not revive one whose queue is gone`() = runTest {
        val env = StationEnv(this)
        env.station.start(mode)
        runCurrent()

        val gate = CompletableDeferred<Unit>()
        env.beforeFetchReturns = { gate.await() }
        env.station.start(NeteaseRoamingModes.byId("RELAX")!!)
        runCurrent()
        val other = env.port.replaceQueue(song(101), song(102))
        gate.complete(Unit)
        runCurrent()

        assertEquals(NeteaseRoamingState(), env.station.state.value)
        assertEquals(other, env.port.queue.value)
    }

    @Test
    fun `a radio keeps topping up behind a shuffled queue without touching shuffle`() = runTest {
        val player = ShufflingPlayerPort()
        player.store.setLocalShuffle(enabled = true, currentSong = null)
        var nextId = 1L
        val station = NeteaseRoamingStation(
            scope = backgroundScope,
            port = player,
            fetchBatch = { List(3) { song(nextId++) } }
        )
        station.start(mode)
        runCurrent()

        val heard = ArrayList<Long>()
        repeat(12) {
            heard += player.currentSong.value!!.id
            assertTrue("放到第 ${heard.size} 首时后面没有歌了", player.advance())
            runCurrent()
        }

        assertEquals("随机打开时也不该重复或漏放", heard.size, heard.toSet().size)
        assertTrue("随机播放是用户的设置，漫游不该改它", player.store.shuffleModeFlow.value)
        assertEquals(mode, station.state.value.mode)
    }

    @Test
    fun `turning shuffle on and off during a radio does not end it`() = runTest {
        val player = ShufflingPlayerPort()
        var nextId = 1L
        val station = NeteaseRoamingStation(
            scope = backgroundScope,
            port = player,
            fetchBatch = { List(3) { song(nextId++) } }
        )
        station.start(mode)
        runCurrent()

        listOf(true, false).forEach { enabled ->
            player.store.setLocalShuffle(enabled, player.currentSong.value)
            repeat(8) {
                assertTrue(player.advance())
                runCurrent()
            }
            assertEquals(enabled, player.store.shuffleModeFlow.value)
            assertEquals(mode, station.state.value.mode)
        }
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
    fun `after a failed refill a song freed from the list is reason enough to try again`() = runTest {
        var calls = 0
        var offline = false
        val env = StationEnv(this, batches = {
            if (offline) throw IOException("offline")
            if (calls++ == 0) List(4) { song(it + 1L) } else listOf(song(9))
        })
        val list = env.dislike(disliked(song(8)), disliked(song(9)))
        env.station.start(mode)
        runCurrent()

        offline = true
        env.port.moveTo(index = 1)
        runCurrent()
        assertEquals(2, env.fetchCount)
        list.entries.value += disliked(song(77))
        runCurrent()
        assertEquals("one more on the list helps nothing", 2, env.fetchCount)
        list.entries.value = listOf(disliked(song(9)), disliked(song(77)))
        runCurrent()
        assertEquals("tried once and still offline", 3, env.fetchCount)

        offline = false
        list.entries.value = listOf(disliked(song(77)))
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L, 4L, 9L), env.port.queue.value.map { it.id })
        assertEquals(4, env.fetchCount)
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
        private val testScope: TestScope,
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
            scope = testScope.backgroundScope,
            port = port,
            fetchBatch = { requested ->
                fetchCount++
                requestedModes += requested
                val batch = batches?.invoke() ?: List(3) { song(nextId++) }
                beforeFetchReturns?.invoke()
                batch
            },
            onFailure = { _, failure, _ -> failures += failure }
        )

        /** 给电台装上一份名单，写回的跳过次数记在返回值里 */
        fun dislike(vararg entries: DislikeEntry): DislikeList = DislikeList(testScope, entries.toList()).also {
            port.dislikes = it.dislikes
            testScope.runCurrent()
        }
    }

    private class DislikeList(scope: TestScope, initial: List<DislikeEntry>) {
        val entries = MutableStateFlow(initial)
        val rejected = ArrayList<Set<DislikeEntryRevision>>()
        val dislikes = PlaybackDislikes(
            entries, MutableStateFlow(true), scope.backgroundScope,
            record = { rejected, _ ->
                this.rejected += rejected
                entries.value = entries.value.map { if (it.revision in rejected) it.copy(suppressUsed = it.suppressUsed + 1) else it }
                emptyList()
            },
            queueIsShared = { false }, onReleased = { _, _ -> }, nowMs = { 0L }
        )
    }

    private class FakeRoamingPort : RoamingPlayerPort {
        override val queue = MutableStateFlow<List<SongItem>>(emptyList())
        override val currentSong = MutableStateFlow<SongItem?>(null)
        override val pendingStartConfirmation = MutableStateFlow<Any?>(null)
        override var dislikes: PlaybackDislikes? = null
        var account: String? = "account-a"
        val playedBatchSizes = ArrayList<Int>()
        var heartbeatOffCount = 0

        /** 为 true 时 play() 先不动队列，像播放器弹出确认框那样把开播压住 */
        var holdPlayForConfirmation = false
        private var heldSongs: List<SongItem>? = null

        /** 为 true 时 play() 什么都不做，像播放命令被拦下那样 */
        var ignorePlay = false

        /** 一起听时房主不让别人加歌 */
        var ignoreAppend = false

        override fun accountKey(): String? = account

        override fun turnOffHeartbeat() {
            heartbeatOffCount++
        }

        override fun play(songs: List<SongItem>) {
            if (ignorePlay) return
            if (holdPlayForConfirmation) {
                heldSongs = songs
                pendingStartConfirmation.value = Any()
                return
            }
            playedBatchSizes += songs.size
            queue.value = songs
            currentSong.value = songs.firstOrNull()
        }

        override fun append(songs: List<SongItem>): Boolean {
            if (!ignoreAppend) queue.value = queue.value + songs
            return !ignoreAppend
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

    /** 用播放器真正的队列存储，验证随机播放打开时的排序、追加和"下一首" */
    private class ShufflingPlayerPort : RoamingPlayerPort {
        val store = PlayerQueueStateStore(SongIdIdentity)
        private val edits = PlayerQueueEditOwner(SongIdIdentity)
        override val queue: StateFlow<List<SongItem>> get() = store.playlistFlow
        override val currentSong = MutableStateFlow<SongItem?>(null)
        override val pendingStartConfirmation = MutableStateFlow<Any?>(null)

        override fun accountKey(): String = "account-a"

        override fun turnOffHeartbeat() = Unit

        override fun play(songs: List<SongItem>) {
            store.startPlayback(PlayerQueueSnapshot.from(songs, 0), shuffleLocally = true)
            publishCurrent()
        }

        override fun append(songs: List<SongItem>): Boolean {
            songs.forEach { song -> store.update { edits.insert(it, song, currentSong.value, QueueInsertPlacement.END)?.queue } }
            return true
        }

        /** 和播放器自动续播走同一条规则；后面没有歌时返回 false */
        fun advance(): Boolean {
            val snapshot = store.snapshot()
            val next = PlayerQueueNavigationOwner.nextStep(
                queueSize = snapshot.playlist.size,
                currentIndex = snapshot.currentIndex,
                repeatMode = QueueRepeatMode.OFF,
                force = false
            ) ?: return false
            store.select(next.index)
            publishCurrent()
            return true
        }

        private fun publishCurrent() {
            val snapshot = store.snapshot()
            currentSong.value = snapshot.playlist[snapshot.currentIndex]
        }
    }

    private object SongIdIdentity : QueueSongIdentity {
        override fun stableKey(song: SongItem): String = song.id.toString()
        override fun sameIdentity(song: SongItem, other: SongItem?): Boolean = song.id == other?.id
        override fun matchKeys(song: SongItem): Set<String> = setOf(stableKey(song))
    }
}

private fun disliked(song: SongItem, count: Int? = null) =
    DislikeEntry(HeartbeatSongIdentity.identityKey(song), DislikeKind.SONG, count, permanent = count == null)

private fun song(id: Long) = SongItem(
    id = id,
    name = "Track $id",
    artist = "Artist",
    album = "Album",
    albumId = 1,
    durationMs = 180_000,
    coverUrl = null
)
