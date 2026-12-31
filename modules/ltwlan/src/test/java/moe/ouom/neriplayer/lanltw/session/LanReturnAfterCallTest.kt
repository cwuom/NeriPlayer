package moe.ouom.neriplayer.lanltw.session

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.core.LanNtpEstimator
import moe.ouom.neriplayer.lanltw.core.LanRoomEngine
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.playback.LanScheduledAudioPort
import moe.ouom.neriplayer.lanltw.transport.LanWebSocketServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 成员的会话和房间的规则都是真的，只是发给成员的消息可以在路上耽搁一会儿 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LanReturnAfterCallTest {
    private val main = newSingleThreadContext("lan-main")
    private val clock = LanClock { System.nanoTime() / 1_000_000.0 }

    @Before fun useOwnMainThread() = Dispatchers.setMain(main)

    @After fun releaseMainThread() {
        Dispatchers.resetMain()
        main.close()
    }

    /** 通话中系统在装载时就不让出声 */
    private class Port : LanPlaybackPort, LanScheduledAudioPort {
        private val estimator = LanNtpEstimator()
        var inCall = false
        var playing = false
        override var preparedMediaId: String? = null
        override val preparationError get() = if (inCall) "AUDIO_SUSPENDED" else "SOURCE"
        override val outputLatencyMs = 0.0
        override fun supported() = true
        override fun currentTrack() = SONG
        override fun positionSeconds() = 0.0
        override fun isPlaying() = playing
        override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean) = LanPreparedSource(track, STREAM)
        override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
            playing = false
            preparedMediaId = STREAM.mediaId.takeUnless { inCall }
            return !inCall
        }
        override fun ready(track: ListenTogetherTrack) = preparedMediaId != null
        override fun play() = Unit
        override fun pause() { playing = false }
        override fun seek(positionSeconds: Double) = Unit
        override suspend fun setMediaVolume(value: Float) = Unit
        override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) = Unit
        override fun end() = pause()
        override suspend fun initializeAudio() = Unit
        override suspend fun resetAudioClock() = estimator.reset()
        override suspend fun receiveProbe(message: LanMessage, receivedAt: Double) = estimator.response(message, receivedAt)
        override suspend fun armAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int) = !inCall
        override suspend fun commitAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean { playing = true; return true }
        override suspend fun scheduleAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean { playing = false; return true }
        override fun cancelAudioSchedule() = pause()
        override fun changeAudioNudge(value: Int, delta: Int) = Unit
    }

    private inner class Room {
        private val scope = CoroutineScope(SupervisorJob() + main)
        private val http = OkHttpClient()
        private var member = ""
        private val onTheWay = ArrayDeque<LanMessage>()
        private var delayedFrom: String? = null
        private val engine = LanRoomEngine("room", "Room", clock) { peer, message ->
            if (peer == HOST) scope.launch { answerAsHost(message) } else deliver(message)
        }
        private val server = LanWebSocketServer("room", "secret", clock,
            onJoin = { peer, name, _, _ -> scope.launch { member = peer; engine.join(peer, name, host = false) } },
            onMessage = { peer, message -> scope.launch { if (message.type != "NTP_REQUEST") engine.request(peer, message) } },
            onLeave = { peer -> scope.launch { engine.leave(peer) } }, onFatal = {})
        val port = Port()
        val session = LanSessionManager(RuntimeEnvironment.getApplication(), http, port, { false }, {}, clock = clock)
        val state get() = session.state.value
        val plan get() = engine.snapshot().playback

        private fun deliver(message: LanMessage) {
            if (onTheWay.isEmpty() && message.type != delayedFrom) server.sendTo(member, message) else onTheWay += message
        }

        private fun answerAsHost(message: LanMessage) {
            val load = message.event?.takeIf { it.type == "LOAD_AUDIO_SOURCE" }
            when {
                message.type == "LAN_HOST_PLAY" -> engine.request(HOST,
                    LanMessage("LAN_STREAM_PUBLISHED", loadGeneration = message.loadGeneration, streamResource = STREAM))
                load != null -> report("AUDIO_SOURCE_READY", load.revision)
                message.type == "LAN_ARM_PLAYBACK" -> report("LAN_OUTPUT_READY", message.revision)
            }
        }
        private fun report(type: String, revision: Long?) =
            engine.request(HOST, LanMessage(type, revision = revision, loadGeneration = revision, mediaId = STREAM.mediaId))

        fun pressPlay(intent: String = "PLAY_PAUSE") =
            engine.request(HOST, LanMessage("PLAY", intent = intent, track = SONG, trackTimeSeconds = 0.0))
        fun pressPause() = engine.request(HOST, LanMessage("PAUSE"))

        suspend fun <T> act(block: () -> T): T = withContext(main) { block() }
        suspend fun waitUntil(what: String, done: () -> Boolean) {
            val reached = withTimeoutOrNull(15_000) { while (!act(done)) delay(10); true }
            assertTrue("$what: ${act { "playing=${port.playing} $plan $state" }}", reached == true)
        }

        suspend fun open() {
            server.start()
            act { engine.join(HOST, "host", host = true); pressPlay("NEXT") }
            val address = server.ready.await()
            act { session.join("127.0.0.1:$address", "room", "member") }
            waitUntil("both play") { state.synced && plan.playing && port.playing }
        }

        /** 房间在通话中开始放，没算上成员；告诉它的那条暂停状态还在路上 */
        suspend fun startWithoutTheMember() {
            act { pressPause() }
            waitUntil("paused") { !port.playing && state.room?.playback?.playing == false }
            act { port.inCall = true; delayedFrom = "LAN_PAUSED_STATE"; pressPlay() }
            waitUntil("the others play") { plan.playing && onTheWay.isNotEmpty() }
            act { assertEquals("AUDIO_SUSPENDED" to false, state.error to state.audioSuspended) }
        }

        /** 房主先收到成员的 SYNC，之前压着的消息才陆续送到 */
        suspend fun syncBeforeTheMailArrives() {
            val before = act { plan.revision.also { session.sync() } }
            waitUntil("the host prepares again") { plan.revision > before }
            act {
                delayedFrom = null
                while (onTheWay.isNotEmpty()) server.sendTo(member, onTheWay.removeFirst())
            }
        }

        /** 返回成员有没有真的离开 */
        suspend fun close(): Boolean {
            act { session.leave() }
            val hasLeft = withTimeoutOrNull(10_000) { while (act { state.active }) delay(10); true } == true
            server.stop(500)
            scope.cancel()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
            return hasLeft
        }
    }

    private fun inRoom(block: suspend Room.() -> Unit) = runBlocking {
        val room = withContext(main) { Room() }
        // 先收好尾再报告，测试本身的失败排在前面
        val result = runCatching { room.open(); room.block() }
        val hasLeft = room.close()
        result.getOrThrow()
        assertTrue("the member did not leave the room", hasLeft)
    }

    @Test(timeout = 60_000)
    fun `a paused state from before the return does not silence the member again`() = inRoom {
        startWithoutTheMember()
        act { port.inCall = false }
        syncBeforeTheMailArrives()
        waitUntil("the member plays again") { plan.playing && port.playing }
        assertFalse(state.audioSuspended)
        assertNull(state.error)
    }

    @Test(timeout = 60_000)
    fun `synchronizing while the call goes on still counts as silent`() = inRoom {
        startWithoutTheMember()
        syncBeforeTheMailArrives()
        waitUntil("left out again") { plan.playing && state.audioSuspended }
        assertFalse(port.playing)
        act { port.inCall = false; session.sync() }
        waitUntil("the member plays again") { plan.playing && port.playing }
    }

    private companion object {
        const val HOST = "host"
        val SONG = ListenTogetherTrack("netease:1", "netease", "1", name = "Synthetic track", artist = "Test", durationMs = 120_000)
        val STREAM = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg")
    }
}
