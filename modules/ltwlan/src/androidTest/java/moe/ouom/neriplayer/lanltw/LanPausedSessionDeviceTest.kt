package moe.ouom.neriplayer.lanltw

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanPausedSessionDeviceTest {
    private val song = ListenTogetherTrack("netease:123", "netease", "123", name = "Fixture", artist = "Test", durationMs = 120_000)
    private val stream = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg")

    private inner class Port(clock: LanClock) : LanSessionTestAudioPort(clock), LanPlaybackPort {
        val playing = MutableStateFlow(false)
        val sourceStarts = MutableStateFlow(0)
        var nextSourceGate: CompletableDeferred<Unit>? = null
        var sourceCancelled = false
        override val preparedMediaId = stream.mediaId
        override fun currentTrack() = song
        override fun positionSeconds() = 0.0
        override fun isPlaying() = playing.value
        override fun supported() = true
        override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean): LanPreparedSource {
            sourceStarts.value++
            val gate = nextSourceGate
            nextSourceGate = null
            try { gate?.await() }
            catch (cancelled: CancellationException) { sourceCancelled = true; throw cancelled }
            return LanPreparedSource(track, stream)
        }
        override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double) = track == song
        override fun ready(track: ListenTogetherTrack) = track == song
        override fun play() { playing.value = true }
        override fun pause() { playing.value = false }
        override fun seek(positionSeconds: Double) = Unit
        override fun playFixture() = play()
        override fun pauseFixture() = pause()
        override fun seekFixture(position: Double) = seek(position)
        override suspend fun setMediaVolume(value: Float) = Unit
        override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) = Unit
        override fun end() = pause()
    }

    private inner class PausedPair {
        val http = OkHttpClient()
        private val clock = LanClock { SystemClock.elapsedRealtimeNanos() / 1_000_000.0 }
        val hostPort = Port(clock)
        val memberPort = Port(clock)
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = LanSessionManager(context, http, hostPort, { false }, {}, clock = clock)
        val member = LanSessionManager(context, http, memberPort, { false }, {}, clock = clock)

        suspend fun start(knownRoom: Boolean = true) {
            withContext(Dispatchers.Main) { host.host("Host") }
            val ready = withTimeout(15_000) { host.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
            withContext(Dispatchers.Main) { member.join("127.0.0.1:${ready.port}", ready.room!!.id.takeIf { knownRoom }, "Member") }
            withTimeout(15_000) { member.state.first { it.synced && it.room?.members?.size == 2 && !it.preparing } }
        }

        suspend fun close() {
            withContext(Dispatchers.Main) { member.leave(); host.leave() }
            try {
                withTimeout(10_000) { member.state.first { !it.active }; host.state.first { !it.active } }
            } finally {
                http.dispatcher.executorService.shutdown()
                http.connectionPool.evictAll()
            }
        }
    }

    @Test(timeout = 40_000)
    fun aManualIpJoinPinsTheConfirmedRoomBeforeReconnecting() = runBlocking {
        val pair = PausedPair()
        try {
            pair.start(knownRoom = false)
            val before = pair.member.state.value
            val hello = LanSessionManager::class.java.getDeclaredField("hello").apply { isAccessible = true }
            withContext(Dispatchers.Main) {
                assertEquals("reconnection must not enter a replacement room at the same address",
                    before.room!!.id, (hello.get(pair.member) as LanMessage).roomId)
                simulateConnectionLoss(pair.member)
            }
            val recovered = withTimeout(20_000) { pair.member.state.first {
                !it.active || (it.synced && it.selfId != before.selfId)
            } }
            assertTrue(recovered.active)
            assertEquals(before.room!!.id, recovered.room?.id)
        } finally { pair.close() }
    }

    @Test(timeout = 40_000)
    fun aPausedHostsTemporaryControlDisconnectDoesNotDestroyTheRoom() = runBlocking {
        val pair = PausedPair()
        try {
            pair.start()
            val before = pair.host.state.value
            val roomId = checkNotNull(before.room).id
            val receiver = connectionReceiver(pair.host)
            withContext(Dispatchers.Main) {
                simulateConnectionLoss(pair.host)
                assertFalse("a disconnected receiver must stop, whether its channel closes normally or is cancelled", receiver.isActive)
            }
            val recovered = withTimeout(15_000) { pair.host.state.first {
                !it.active || (it.synced && it.selfId != before.selfId)
            } }
            assertTrue("temporary loopback loss must preserve the owned room", recovered.active)
            assertEquals(roomId, recovered.room?.id)
            assertNotSame(receiver, connectionReceiver(pair.host))
            withTimeout(10_000) {
                pair.member.state.first { it.room?.members?.any { member -> member.host && member.id == recovered.selfId } == true }
            }
            assertTrue(pair.member.state.value.active)
            assertEquals(roomId, pair.member.state.value.room?.id)
            assertFalse(pair.hostPort.playing.value)
            assertFalse(pair.memberPort.playing.value)
        } finally { pair.close() }
    }

    @Test(timeout = 45_000)
    fun aPausedMemberKeepsRetryingAfterTheOldFifteenFailureLimit() = runBlocking {
        val pair = PausedPair()
        try {
            pair.start()
            val before = pair.member.state.value
            withContext(Dispatchers.Main) {
                LanSessionManager::class.java.getDeclaredField("attempts").apply { isAccessible = true }.setInt(pair.member, 14)
                simulateConnectionLoss(pair.member)
            }
            val recovered = withTimeout(20_000) { pair.member.state.first {
                !it.active || (it.synced && it.selfId != before.selfId)
            } }
            assertTrue("a temporary background outage must not turn into a permanent leave", recovered.active)
            assertEquals(before.room!!.id, recovered.room?.id)
            assertFalse(pair.memberPort.playing.value)
        } finally { pair.close() }
    }

    @Test(timeout = 35_000)
    fun aPlayTapPublishesItsPendingIntentImmediatelyAndCanBeCancelledBeforeTheReply() = runBlocking {
        val pair = PausedPair()
        try {
            pair.start()
            withContext(Dispatchers.Main) {
                pair.host.requestPlayback("TOGGLE", song, 0.0)
                assertEquals(true, pair.host.state.value.pendingPlayback)
                assertFalse("feedback must not pretend audio has started", pair.hostPort.playing.value)
                pair.host.requestPlayback("TOGGLE", song, 0.0)
                assertEquals(false, pair.host.state.value.pendingPlayback)
            }
            withTimeout(10_000) { pair.host.state.first { it.pendingPlayback == null && !it.preparing } }
            assertFalse(pair.hostPort.playing.value)
            assertFalse(pair.memberPort.playing.value)
        } finally { pair.close() }
    }

    private fun simulateConnectionLoss(manager: LanSessionManager) {
        LanSessionManager::class.java.getDeclaredMethod("lost").apply { isAccessible = true }.invoke(manager)
    }

    private fun connectionReceiver(manager: LanSessionManager): Job =
        LanSessionManager::class.java.getDeclaredField("connectionReceiver").apply { isAccessible = true }.get(manager) as Job

    @Test(timeout = 45_000)
    fun disconnectingDuringSourceResolutionCancelsTheOldSourceAndRecoversPaused() = runBlocking {
        val pair = PausedPair()
        val oldSource = CompletableDeferred<Unit>()
        try {
            pair.start()
            val oldClient = pair.host.state.value.selfId
            withContext(Dispatchers.Main) {
                pair.hostPort.nextSourceGate = oldSource
                pair.host.requestPlayback("NEXT", song, 0.0)
            }
            withTimeout(10_000) { pair.hostPort.sourceStarts.first { it >= 2 } }
            withContext(Dispatchers.Main) { simulateConnectionLoss(pair.host) }
            val recovered = withTimeout(20_000) { pair.host.state.first {
                !it.active || (it.synced && it.selfId != oldClient && !it.preparing)
            } }
            assertTrue(recovered.active)
            assertTrue(pair.hostPort.sourceCancelled)
            withTimeout(10_000) { pair.hostPort.sourceStarts.first { it >= 3 } }
            assertFalse(pair.hostPort.playing.value)
            assertFalse(pair.memberPort.playing.value)
            oldSource.complete(Unit)
            delay(100)
            assertEquals(3, pair.hostPort.sourceStarts.value)
        } finally { oldSource.complete(Unit); pair.close() }
    }

    @Test(timeout = 75_000)
    fun pausedHostAndMemberKeepTheirConnectionsAcrossMissedHeartbeatPeriods() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val skippedMs = AtomicLong()
        val clock = LanClock { SystemClock.elapsedRealtimeNanos() / 1_000_000.0 + skippedMs.get() }
        val hostPort = Port(clock)
        val memberPort = Port(clock)
        val host = LanSessionManager(context, http, hostPort, { false }, {}, clock = clock)
        val member = LanSessionManager(context, http, memberPort, { false }, {}, clock = clock)
        suspend fun awaitBothPlaying(value: Boolean) = withTimeout(10_000L) {
            hostPort.playing.first { it == value }
            memberPort.playing.first { it == value }
        }
        try {
            withContext(Dispatchers.Main) { host.host("Host") }
            val hosting = withTimeout(15_000L) { host.state.first { it.synced && it.room?.playback?.track == song && !it.preparing } }
            val roomId = checkNotNull(hosting.room).id
            withContext(Dispatchers.Main) { member.join("127.0.0.1:${hosting.port}", roomId, "Member") }
            val joined = withTimeout(15_000L) { member.state.first { it.synced && it.room?.members?.size == 2 && !it.preparing } }
            val hostId = checkNotNull(hosting.selfId)
            val memberId = checkNotNull(joined.selfId)

            fun assertOriginalRoom() {
                for ((manager, selfId) in listOf(host to hostId, member to memberId)) {
                    val state = manager.state.value
                    assertEquals("room for $selfId (${state.phase}, ${state.error})", roomId, state.room?.id)
                    assertEquals(selfId, state.selfId)
                    assertTrue(state.synced)
                    assertEquals(setOf(hostId, memberId), state.room?.members?.map { it.id }?.toSet())
                }
            }
            repeat(2) {
                // 模拟暂停后进程重新得到调度，两个角色和网络线程共享同一单调时间
                withContext(Dispatchers.Main) { skippedMs.addAndGet(90_000) }
                delay(5_500L)
                assertOriginalRoom()
                assertFalse(host.state.value.room!!.playback.playing)
                assertFalse(member.state.value.room!!.playback.playing)
                assertFalse(hostPort.playing.value)
                assertFalse(memberPort.playing.value)
            }

            withContext(Dispatchers.Main) { host.requestPlayback("PLAY_PAUSE", song, 0.0) }
            awaitBothPlaying(true)
            withContext(Dispatchers.Main) { member.requestPlayback("PAUSE", song, 0.0) }
            awaitBothPlaying(false)
            withContext(Dispatchers.Main) { member.requestPlayback("PLAY_PAUSE", song, 0.0) }
            awaitBothPlaying(true)
            assertOriginalRoom()
        } finally {
            withContext(Dispatchers.Main) { member.leave(); host.leave() }
            try {
                withTimeout(10_000L) { member.state.first { !it.active }; host.state.first { !it.active } }
            } finally {
                http.dispatcher.executorService.shutdown()
                http.connectionPool.evictAll()
            }
        }
    }
}
