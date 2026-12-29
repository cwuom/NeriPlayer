package moe.ouom.neriplayer.lanltw

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.data.model.lan.LanPlayback
import moe.ouom.neriplayer.data.model.lan.LanSessionState
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 三台设备用真实连接组成房间，只有声音输出是假的：有人静音后，其他人照常换歌、跳转和继续播放 */
@RunWith(AndroidJUnit4::class)
class LanSilentMemberDeviceTest {
    private val clock = LanClock { SystemClock.elapsedRealtimeNanos() / 1_000_000.0 }
    private val first = song(1)
    private val second = song(2)

    private fun song(number: Int) = ListenTogetherTrack("netease:$number", "netease", "$number", name = "Synthetic track $number",
        artist = "Test", durationMs = 120_000)
    private fun stream(track: ListenTogetherTrack) =
        LanStreamResource("12345678-1234-1234-1234-12345678900${track.audioId}", "audio/mpeg")
    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private inner class Port : LanSessionTestAudioPort(clock), LanPlaybackPort {
        val plays = MutableStateFlow(0)
        var playing = false
        var position = 0.0
        var prepared: ListenTogetherTrack? = null
        /** 通话中的苹果手机：系统在装载时就不让出声 */
        var refusal: String? = null
        override val preparationError get() = refusal ?: "SOURCE"
        var audioFailure: (String) -> Unit = {}
        override val preparedMediaId get() = prepared?.let { stream(it).mediaId }
        override fun watchAudioFailure(handler: (String) -> Unit) { audioFailure = handler }
        override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean) = LanPreparedSource(track, stream(track))
        override fun currentTrack() = first
        override fun positionSeconds() = position
        override fun isPlaying() = playing
        override fun supported() = true
        override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
            playing = false; position = positionSeconds; prepared = track
            return refusal == null
        }
        override fun ready(track: ListenTogetherTrack) = prepared?.stableKey == track.stableKey
        override fun play() { playing = true; plays.value++ }
        override fun pause() { playing = false }
        override fun seek(positionSeconds: Double) { position = positionSeconds }
        override fun playFixture() = play()
        override fun pauseFixture() = pause()
        override fun seekFixture(position: Double) = seek(position)
        override suspend fun setMediaVolume(value: Float) = Unit
        override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) = Unit
        override fun end() = pause()
    }

    private inner class Phone(val name: String, http: OkHttpClient) {
        val port = Port()
        val session = LanSessionManager(InstrumentationRegistry.getInstrumentation().targetContext, http, port, { false }, {},
            clock = clock, loadPermissions = { LanPermissions(playPause = false, seek = false) })
        val state: LanSessionState get() = session.state.value
        val plan: LanPlayback get() = checkNotNull(state.room).playback
        override fun toString() = "$name(plays=${port.plays.value} playing=${port.playing} position=${port.position} state=$state)"
    }

    private inner class Room {
        private val http = OkHttpClient()
        val host = Phone("host", http)
        val member = Phone("member", http)
        val friend = Phone("friend", http)
        private val phones = listOf(host, member, friend)

        suspend fun open() {
            main { host.session.host("host") }
            val ready = await("host") { host.session.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
            for (phone in listOf(member, friend)) {
                main { phone.session.join("127.0.0.1:${ready.port}", ready.room!!.id, phone.name) }
            }
            await("join") { for (phone in phones) phone.session.state.first { it.synced && it.room?.members?.size == 3 && !it.preparing } }
            expectStart(phones) { host.session.requestPlayback("PLAY_PAUSE", first, 0.0) }
        }

        suspend fun <T> await(step: String, block: suspend () -> T): T = try {
            withTimeout(15_000) { block() }
        } catch (timeout: TimeoutCancellationException) {
            throw AssertionError("$step: $phones").also { it.initCause(timeout) }
        }

        /** 播放中的成员静音只影响自己，房间的这次播放不变 */
        suspend fun silence(vararg silent: Phone) {
            val plan = host.plan
            for (phone in silent) {
                main { phone.port.audioFailure("AUDIO_SUSPENDED") }
                await("silence ${phone.name}") { phone.session.state.first { it.audioSuspended } }
            }
            main {
                assertEquals(plan, host.plan)
                for (phone in phones) assertEquals(phone.name, !phone.state.audioSuspended, phone.port.playing)
            }
        }

        /** 能出声的手机一起起播一次；其余的手机不出声，但歌曲和位置跟上，也不停在准备中 */
        suspend fun expectStart(audible: List<Phone>, block: () -> Unit) {
            val before = phones.associateWith { it.port.plays.value }
            main(block)
            await("start of ${audible.map { it.name }}") {
                for (phone in audible) phone.port.plays.first { it > before.getValue(phone) }
                for (phone in phones) phone.session.state.first { it.room?.playback == host.plan && !it.preparing }
            }
            main {
                assertTrue("$phones", host.plan.playing)
                for (phone in phones) {
                    assertEquals("$phone", before.getValue(phone) + (if (phone in audible) 1 else 0), phone.port.plays.value)
                    assertEquals("$phone", phone in audible, phone.port.playing)
                    assertEquals("$phone", phone !in audible, phone.state.audioSuspended)
                    assertEquals("$phone", host.plan.track?.stableKey, phone.port.prepared?.stableKey)
                    assertEquals("$phone", host.plan.positionSeconds, phone.port.position, .001)
                    assertNull("$phone", phone.state.error)
                    assertNull("$phone", phone.state.pendingPlayback)
                }
            }
        }

        suspend fun expectStop(block: () -> Unit) {
            main(block)
            await("stop") {
                for (phone in phones) phone.session.state.first { it.room?.playback?.playing == false && !it.preparing }
            }
            main { for (phone in phones) assertFalse("$phone", phone.port.playing) }
        }

        suspend fun close() = withContext(NonCancellable) {
            main { phones.reversed().forEach { it.session.leave() } }
            try { await("leave") { for (phone in phones) phone.session.state.first { !it.active } } }
            finally {
                http.dispatcher.executorService.shutdown()
                http.connectionPool.evictAll()
            }
        }
    }

    private fun inRoom(block: suspend Room.() -> Unit) = runBlocking {
        val room = Room()
        try { room.open(); room.block() } finally { room.close() }
    }

    @Test(timeout = 90_000)
    fun theNextSongPlaysForEveryoneElse() = inRoom {
        silence(member)
        expectStart(listOf(host, friend)) { host.session.requestPlayback("NEXT", second, 0.0) }
        assertEquals(second.stableKey, member.plan.track?.stableKey)
        expectStart(listOf(host, friend)) { host.session.requestPlayback("NEXT", first, 0.0) }
    }

    @Test(timeout = 90_000)
    fun aJumpMovesEveryoneElse() = inRoom {
        silence(member)
        expectStart(listOf(host, friend)) { host.session.requestPlayback("SEEK", first, 42.0) }
        assertEquals(42.0, member.plan.positionSeconds, .001)
    }

    @Test(timeout = 90_000)
    fun pausingAndPlayingAgainNeedsNobodyWhoIsSilent() = inRoom {
        silence(member)
        repeat(2) {
            expectStop { host.session.requestPlayback("PAUSE", first, 0.0) }
            expectStart(listOf(host, friend)) { host.session.requestPlayback("PLAY_PAUSE", first, 0.0) }
        }
    }

    @Test(timeout = 90_000)
    fun theHostKeepsPlayingWhenBothMembersAreSilent() = inRoom {
        silence(member, friend)
        expectStart(listOf(host)) { host.session.requestPlayback("NEXT", second, 0.0) }
        expectStart(listOf(host, friend)) { friend.session.sync() }
        expectStart(listOf(host, member, friend)) { member.session.sync() }
    }

    @Test(timeout = 90_000)
    fun aMemberWhoPressesPlayJoinsEveryoneAtTheCurrentPosition() = inRoom {
        silence(member)
        expectStart(listOf(host, friend)) { host.session.requestPlayback("SEEK", first, 30.0) }
        val without = host.plan
        expectStart(listOf(host, member, friend)) { member.session.requestPlayback("PLAY_PAUSE", first, 0.0) }
        assertTrue("the room continues from where it was", host.plan.positionSeconds >= without.positionSeconds)
        assertTrue(host.plan.executeAtMs > without.executeAtMs)
        expectStart(listOf(host, member, friend)) { host.session.requestPlayback("NEXT", second, 0.0) }
    }

    @Test(timeout = 90_000)
    fun aMemberWhoReturnsWhileTheOthersPrepareStartsWithThem() = inRoom {
        silence(member)
        expectStart(listOf(host, friend)) { host.session.requestPlayback("NEXT", second, 0.0) }
        val gate = CompletableDeferred<Unit>()
        val arms = friend.port.armCount.value
        try {
            main { friend.port.armGate = gate; host.session.requestPlayback("SEEK", second, 20.0) }
            await("preparation") {
                friend.port.armCount.first { it > arms }
                member.session.state.first { it.room?.playback?.preparing == true }
            }
            expectStart(listOf(host, member, friend)) {
                member.session.requestPlayback("PLAY_PAUSE", second, 0.0)
                friend.port.armGate = null
                gate.complete(Unit)
            }
        } finally { gate.complete(Unit) }
        assertEquals(20.0, host.plan.positionSeconds, .001)
    }

    @Test(timeout = 90_000)
    fun aMemberWhoReturnsJustBeforeTheAgreedStartMovesItForEveryone() = inRoom {
        silence(member)
        val agreed = CompletableDeferred<LanSessionTestAudioPort.PendingCommit>()
        main { friend.port.commitEntered = agreed; host.session.requestPlayback("SEEK", first, 20.0) }
        val commit = await("agreed start") { agreed.await() }
        // 多出一次起播就说明原先约好的那次没有取消
        expectStart(listOf(host, member, friend)) {
            assertTrue("the test came too late", clock.nowMs() < commit.localDeadlineMs)
            member.session.sync()
        }
        assertTrue(checkNotNull(commit.message.revision) < host.plan.revision)
        assertEquals(20.0, host.plan.positionSeconds, .001)
    }

    @Test(timeout = 90_000)
    fun aPhoneThatCannotLoadDuringACallIsSilentToo() = inRoom {
        for (code in listOf("AUDIO_SUSPENDED", "LOCAL_TRANSFER")) {
            // 已经在放的歌遇到通话时，第二种手机会说成音源的问题
            if (code == "LOCAL_TRANSFER") silence(member)
            main { member.port.refusal = code; host.session.requestPlayback("SEEK", first, 10.0) }
            await("start without the member, $code") {
                host.session.state.first { it.room?.playback?.playing == true && it.room?.playback?.positionSeconds == 10.0 }
                member.session.state.first { it.audioSuspended && it.room?.playback?.playing == true && !it.preparing }
            }
            main { member.port.refusal = null }
            expectStart(listOf(host, friend)) { host.session.requestPlayback("NEXT", second, 0.0) }
            expectStart(listOf(host, member, friend)) { member.session.requestPlayback("PLAY_PAUSE", second, 0.0) }
            expectStart(listOf(host, member, friend)) { host.session.requestPlayback("NEXT", first, 0.0) }
        }
    }

    @Test(timeout = 90_000)
    fun aCallThatEndsWhileTheRoomIsPausedLeavesNoTrace() = inRoom {
        expectStop { host.session.requestPlayback("PAUSE", first, 0.0) }
        main { member.port.refusal = "AUDIO_SUSPENDED"; host.session.requestPlayback("SEEK", first, 10.0) }
        await("paused jump") {
            for (phone in listOf(host, member, friend)) phone.session.state.first { it.room?.playback?.positionSeconds == 10.0 && !it.preparing }
        }
        assertFalse(member.state.audioSuspended)
        assertNull(host.state.error)
        main { member.port.refusal = null }
        expectStart(listOf(host, member, friend)) { host.session.requestPlayback("PLAY_PAUSE", first, 10.0) }
    }

    @Test(timeout = 90_000)
    fun aSilentHostStillPausesTheWholeRoom() = inRoom {
        silence(member)
        expectStart(listOf(host, friend)) { host.session.requestPlayback("NEXT", second, 0.0) }
        expectStop { host.port.audioFailure("AUDIO_SUSPENDED") }
        assertTrue(host.state.audioSuspended)
        expectStart(listOf(host, friend)) { host.session.requestPlayback("PLAY_PAUSE", second, 0.0) }
    }
}
