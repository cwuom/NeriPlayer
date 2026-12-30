package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.lan.LanPlayback
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanScheduledAudioPort
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 三台手机用正式的播放引擎组成真实房间，其中有人没了声音。只有打断通知是模拟的，来电和拔掉耳机走的是同一个入口 */
@RunWith(AndroidJUnit4::class)
class LanSilentMemberInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val song = track(1)
    private val nextSong = track(2)

    private fun track(number: Int) = ListenTogetherTrack("netease:$number", "netease", "$number", name = "Synthetic track $number",
        artist = "Test", durationMs = 14_000)

    @Test(timeout = 180_000L)
    fun theOthersKeepListeningTogetherAndTheSilentMemberCanComeBack() = inRoom {
        silence(member)
        expectStart("next song", listOf(host, friend)) { host.session.requestPlayback("NEXT", nextSong, 0.0) }
        assertEquals(nextSong.stableKey, host.plan?.track?.stableKey)
        expectStart("jump", listOf(host, friend)) { host.session.requestPlayback("SEEK", nextSong, 4.0) }
        assertTrue(diagnostics(), checkNotNull(host.plan).positionSeconds >= 4.0)
        expectStop("pause") { host.session.requestPlayback("PAUSE", nextSong, 0.0) }
        expectStart("play again", listOf(host, friend)) { host.session.requestPlayback("PLAY_PAUSE", nextSong, 0.0) }
        val position = host.audio.positionSeconds()
        expectStart("member is back", listOf(host, member, friend)) { member.session.sync() }
        assertTrue(diagnostics(), host.audio.positionSeconds() > position)
        expectStart("next song together", listOf(host, member, friend)) { host.session.requestPlayback("NEXT", song, 0.0) }
    }

    @Test(timeout = 180_000L)
    fun theHostPlaysOnWhenBothMembersAreSilent() = inRoom {
        silence(member, friend)
        expectStart("next song", listOf(host)) { host.session.requestPlayback("NEXT", nextSong, 0.0) }
        expectStart("friend is back", listOf(host, friend)) { friend.session.requestPlayback("PLAY_PAUSE", nextSong, 0.0) }
    }

    @Test(timeout = 180_000L)
    fun aSilentHostPausesEveryone() = inRoom {
        silence(member)
        expectStart("jump", listOf(host, friend)) { host.session.requestPlayback("SEEK", song, 2.0) }
        expectStop("host interrupted") { host.port.interrupt() }
        assertTrue(diagnostics(), host.session.state.value.audioSuspended)
        delay(1_000)
        assertFalse(diagnostics(), phones.any { it.audio.isPlaying() })
        expectStart("host is back", listOf(host, friend)) { host.session.requestPlayback("PLAY_PAUSE", song, 0.0) }
    }

    /** 与 LanPlayerAdapter 一样把引擎交给房间，另外留住打断入口 */
    private class InterruptiblePort(audio: LanEngineRoomPort) : LanPlaybackPort by audio, LanScheduledAudioPort by audio {
        private val engine = audio
        private var failed: (String) -> Unit = {}
        override fun watchAudioFailure(handler: (String) -> Unit) {
            failed = handler
            engine.watchAudioFailure(handler)
        }
        fun interrupt() = failed("AUDIO_SUSPENDED")
    }

    private inner class Phone(val name: String, http: OkHttpClient, file: File? = null) {
        val audio = LanEngineRoomPort(context, takesAudioFocus = false, file)
        val port = InterruptiblePort(audio)
        val session = LanSessionManager(context, http, port, { false }, {})
        val plan: LanPlayback? get() = session.state.value.room?.playback
    }

    private inner class Room(http: OkHttpClient, file: File) {
        val host = Phone("host", http, file)
        val member = Phone("member", http)
        val friend = Phone("friend", http)
        val phones = listOf(host, member, friend)

        fun diagnostics() = phones.joinToString("\n") {
            "${it.name}: error=${it.session.state.value.error} preparing=${it.session.state.value.preparing} " +
                "suspended=${it.session.state.value.audioSuspended} plan=${it.plan} ${it.audio.audioDiagnostics()}"
        }

        suspend fun open() {
            host.session.host("host")
            val open = withTimeout(15_000) { host.session.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
            for (phone in listOf(member, friend)) phone.session.join("127.0.0.1:${open.port}", checkNotNull(open.room).id, phone.name)
            waitUntil("join") { phones.all { it.session.state.value.run { synced && room?.members?.size == 3 && !preparing } } }
            expectStart("first start", phones) { host.session.requestPlayback("NEXT", song, 0.0) }
        }

        suspend fun silence(vararg silent: Phone) {
            val plan = host.plan
            silent.forEach { it.port.interrupt() }
            delay(500)
            for (phone in phones) {
                assertEquals("${phone.name}\n${diagnostics()}", phone in silent, phone.session.state.value.audioSuspended)
                assertEquals("${phone.name}\n${diagnostics()}", phone !in silent, phone.audio.isPlaying())
            }
            assertEquals("an interruption leaves the running playback alone", plan, host.plan)
        }

        suspend fun expectStart(step: String, audible: List<Phone>, request: () -> Unit) {
            startLikeAUser(step, audible, request)
            val plan = checkNotNull(host.plan)
            assertTrue("$step\n${diagnostics()}", plan.playing && audible.all { it.audio.isPlaying() })
            val positions = audible.map { it.audio.positionSeconds() * 1000 }
            assertEquals("$step: $positions\n${diagnostics()}", positions.max(), positions.min(), 250.0)
            waitUntil(step) { phones.all { it.plan == plan && !it.session.state.value.preparing } }
            for (phone in phones) {
                assertNull("$step\n${diagnostics()}", phone.session.state.value.error)
                assertEquals("$step\n${diagnostics()}", phone !in audible, phone.session.state.value.audioSuspended)
                assertEquals("$step\n${diagnostics()}", phone in audible, phone.audio.isPlaying())
                assertEquals("$step\n${diagnostics()}", host.audio.preparedMediaId, phone.audio.preparedMediaId)
            }
        }

        private suspend fun startLikeAUser(step: String, audible: List<Phone>, request: () -> Unit) {
            var revision = host.plan?.revision ?: -1
            request()
            var refusals = 0
            while (!startsAfter(revision, audible)) {
                // 模拟器的输出偶尔在起播前断流，房间按设计拒绝这次起播；只有这个原因才像用户那样再按一次播放
                if (!refusedByUnderrun(audible) || refusals++ == 3) throw AssertionError("$step did not start\n${diagnostics()}")
                revision = checkNotNull(host.plan).revision
                host.session.requestPlayback("PLAY_PAUSE", song, 0.0)
            }
        }

        /** 等到约定时间过去半秒，再比较各台手机的位置 */
        private suspend fun startsAfter(revision: Long, audible: List<Phone>): Boolean = withTimeoutOrNull(12_000) {
            while (true) {
                val plan = host.plan
                if (host.session.state.value.error != null) return@withTimeoutOrNull false
                if (plan != null && plan.playing && plan.revision > revision && audible.all { it.audio.isPlaying() } &&
                    SystemClock.elapsedRealtimeNanos() / 1_000_000.0 > plan.executeAtMs + 500) return@withTimeoutOrNull true
                delay(20)
            }
            false
        } ?: false

        private fun refusedByUnderrun(audible: List<Phone>) = host.session.state.value.error == "LOAD_TIMEOUT" &&
            audible.any { "prerollFailure=audio-underrun" in it.audio.audioDiagnostics() }

        suspend fun expectStop(step: String, request: () -> Unit) {
            request()
            waitUntil(step) { phones.all { it.plan?.playing == false && !it.audio.isPlaying() } }
        }

        private suspend fun waitUntil(step: String, reached: () -> Boolean) = try {
            withTimeout(10_000) { while (!reached()) delay(20) }
        } catch (timeout: TimeoutCancellationException) {
            throw AssertionError("$step\n${diagnostics()}").also { it.initCause(timeout) }
        }

        suspend fun close() {
            phones.reversed().forEach { it.session.leave() }
            withTimeout(10_000) { for (phone in phones) phone.session.state.first { !it.active } }
        }
    }

    private fun inRoom(block: suspend Room.() -> Unit): Unit = runBlocking {
        val file = File.createTempFile("lan-silent-member-", ".flac", context.cacheDir)
        val http = OkHttpClient()
        try {
            instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            withContext(Dispatchers.Main) {
                val room = Room(http, file)
                try {
                    room.open()
                    room.block()
                } finally {
                    // 整体超时会取消协程，不退出房间会影响后面的测试
                    withContext(NonCancellable) { room.close() }
                }
            }
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
            file.delete()
        }
    }
}
