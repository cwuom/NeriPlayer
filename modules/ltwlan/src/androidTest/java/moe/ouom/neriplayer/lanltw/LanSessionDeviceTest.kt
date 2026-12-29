package moe.ouom.neriplayer.lanltw

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.data.model.lan.LanSessionState
import moe.ouom.neriplayer.data.model.lan.LanSharedLyricLine
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.media.LanMediaDownload
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanPresentationCodec
import moe.ouom.neriplayer.lanltw.media.LanReadableMedia
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanSessionDeviceTest {
    private data class MediaEndpoint(val url: HttpUrl, val port: Int, val token: String)

    private val song = ListenTogetherTrack("netease:123", "netease", "123", name = "Synthetic test track", artist = "Test", durationMs = 120000)
    private val stream = LanStreamResource("12345678-1234-1234-1234-123456789abc", "audio/mpeg")
    private inner class Port(initiallyPlaying: Boolean = false, private val acceptedTracks: Set<String> = setOf(song.stableKey)) : LanSessionTestAudioPort(
        LanClock { SystemClock.elapsedRealtimeNanos() / 1_000_000.0 }
    ), LanPlaybackPort {
        override val preparedMediaId: String = stream.mediaId
        val plays = MutableStateFlow(0)
        val gain = MutableStateFlow(1f)
        val receivedPresentation = MutableStateFlow<LanSharedPresentation?>(null)
        val presentationUpdates = MutableStateFlow<LanSharedPresentation?>(null)
        val endpoint = CompletableDeferred<MediaEndpoint>()
        var mediaServer: LanMediaServer? = null
        var playing = initiallyPlaying
        var mutedForSleep = false
        var completed: (ListenTogetherTrack?, Boolean) -> Unit = { _, _ -> }
        val boundaries = MutableStateFlow<Boolean?>(null)
        override fun muteHostForSleep(muted: Boolean) { mutedForSleep = muted }
        override fun watchHostTrackEnd(handler: (ListenTogetherTrack?, Boolean) -> Unit) { completed = handler }
        override fun roomTrackEnded(lastInPlaylist: Boolean) { boundaries.value = lastInPlaylist }
        var position = 0.0
        var ended = true
        var audioFailure: (String) -> Unit = {}
        override fun watchAudioFailure(handler: (String) -> Unit) { audioFailure = handler }
        fun reportError(code: String) = audioFailure(code)
        var playbackRefilled: (String) -> Unit = {}
        private var preparedTrackKey: String? = null
        override fun watchPlaybackRefill(handler: (String) -> Unit) { playbackRefilled = handler }
        var resolve: suspend (ListenTogetherTrack) -> LanPreparedSource = { LanPreparedSource(it, stream) }
        override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean) = resolve(track)
        override fun sharedPresentationUpdates(track: ListenTogetherTrack, mediaId: String) =
            presentationUpdates.filterNotNull()
        override fun sharedPresentation(track: ListenTogetherTrack, presentation: LanSharedPresentation?) {
            receivedPresentation.value = presentation
        }
        override fun hostMediaServer(server: LanMediaServer) { mediaServer = server }
        override fun mediaEndpoint(controlUrl: String, port: Int, token: String) {
            endpoint.complete(MediaEndpoint(controlUrl.toHttpUrl(), port, token))
        }
        override fun currentTrack() = song
        override fun positionSeconds() = position
        override fun isPlaying() = playing
        override fun supported() = true
        override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
            playing = false
            position = positionSeconds
            preparedTrackKey = track.stableKey.takeIf(acceptedTracks::contains)
            return preparedTrackKey != null
        }
        override fun ready(track: ListenTogetherTrack) = preparedTrackKey == track.stableKey
        override fun play() { playing = true; plays.value++ }
        override fun pause() { playing = false }
        override fun seek(positionSeconds: Double) { position = positionSeconds }
        override fun playFixture() = play()
        override fun pauseFixture() = pause()
        override fun seekFixture(position: Double) = seek(position)
        override suspend fun setMediaVolume(value: Float) { gain.value = value }
        override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) {
            ended = false
            playing = false
        }
        override fun end() {
            if (ended) return
            playing = false
            ended = true
        }
    }
    private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    @Test fun destroyingTheHostRoomEndsMembersInsteadOfStartingReconnects() = runBlocking {
        withPreparedSessionPair { host, guest, hostPort, guestPort ->
            main { host.leave() }
            val exited = withTimeout(3_000) { guest.state.first { !it.active } }
            assertNull(exited.error)
            assertFalse(exited.preparing)
            assertTrue(guestPort.ended)
            withTimeout(3_000) { host.state.first { !it.active } }
            assertTrue(hostPort.ended)
            delay(1_200)
            assertFalse(guest.state.value.active)
        }
    }

    @Test fun aMemberLeavingKeepsTheHostRoomOpen() = runBlocking {
        withPreparedSessionPair { host, guest, hostPort, guestPort ->
            main { guest.leave() }
            withTimeout(3_000) { guest.state.first { !it.active } }
            withTimeout(3_000) { host.state.first { it.room?.members?.size == 1 } }
            assertTrue(host.state.value.active)
            assertFalse(hostPort.ended)
            assertTrue(guestPort.ended)
        }
    }

    private suspend fun withPreparedSessionPair(block: suspend (LanSessionManager, LanSessionManager, Port, Port) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val hostPort = Port()
        val guestPort = Port()
        val host = LanSessionManager(context, http, hostPort, { false }, {})
        val guest = LanSessionManager(context, http, guestPort, { false }, {})
        try {
            main { host.host("Host") }
            val hosting = withTimeout(15_000) { host.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
            main { guest.join("127.0.0.1:${hosting.port}", hosting.room!!.id, "Guest") }
            withTimeout(15_000) { guest.state.first { it.synced && it.room?.members?.size == 2 && !it.preparing } }
            block(host, guest, hostPort, guestPort)
        } finally {
            closePair(host, guest, http)
        }
    }

    private suspend fun closePair(host: LanSessionManager, guest: LanSessionManager, http: OkHttpClient) {
        try {
            main { guest.leave(); host.leave() }
            withTimeout(10_000) { guest.state.first { !it.active }; host.state.first { !it.active } }
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    /** 静音的成员也会收到同一份房间状态，只是自己不出声 */
    private suspend fun LanSessionManager.awaitPlayingRoom(): LanSessionState =
        state.first { it.room?.playback?.playing == true && !it.preparing }

    @Test(timeout = 45_000)
    fun guestFocusLossDuringArmingImmediatelyStartsTheHostWithoutTheGuest() = runBlocking {
        withPreparedSessionPair { host, guest, hostPort, guestPort ->
            val gate = CompletableDeferred<Unit>()
            try {
                main { guestPort.armGate = gate; host.requestPlayback("PLAY_PAUSE", song, 0.0) }
                withTimeout(10_000) { guestPort.armCount.first { it > 0 } }
                val memberIds = checkNotNull(host.state.value.room).members.map { it.id }.toSet()
                assertEquals("the room still waits for the guest", 0, hostPort.plays.value)
                main { guestPort.reportError("AUDIO_SUSPENDED") }
                withTimeout(5_000) {
                    hostPort.plays.first { it == 1 }
                    host.awaitPlayingRoom()
                    guest.awaitPlayingRoom()
                }
                main {
                    for (manager in listOf(host, guest)) {
                        val room = checkNotNull(manager.state.value.room)
                        assertEquals(memberIds, room.members.map { it.id }.toSet())
                        assertEquals(host.state.value.room?.playback, room.playback)
                        assertNull(manager.state.value.error)
                    }
                    assertTrue(hostPort.playing)
                    assertFalse(guestPort.playing)
                    assertEquals(1, hostPort.plays.value)
                    assertEquals(0, guestPort.plays.value)
                    assertTrue(guest.state.value.audioSuspended)
                }
            } finally { gate.complete(Unit) }
        }
    }

    @Test(timeout = 45_000)
    fun guestFocusLossDuringCommitCancelsOnlyItsOwnFutureStart() = runBlocking {
        withPreparedSessionPair { host, guest, hostPort, guestPort ->
            val entered = CompletableDeferred<LanSessionTestAudioPort.PendingCommit>()
            val cancelled = CompletableDeferred<Double>()
            val release = CompletableDeferred<Unit>()
            try {
                main {
                    guestPort.commitEntered = entered
                    guestPort.commitCancelled = cancelled
                    guestPort.commitGate = release
                    host.requestPlayback("PLAY_PAUSE", song, 0.0)
                }
                val committed = withTimeout(10_000) { entered.await() }
                val revision = checkNotNull(committed.message.revision)
                val memberIds = checkNotNull(host.state.value.room).members.map { it.id }.toSet()
                main { guestPort.reportError("AUDIO_SUSPENDED") }
                withTimeout(5_000) {
                    assertTrue("guest must cancel its pending output before the commit deadline",
                        cancelled.await() < committed.localDeadlineMs)
                    hostPort.plays.first { it == 1 }
                    host.awaitPlayingRoom()
                    guest.awaitPlayingRoom()
                    while (SystemClock.elapsedRealtimeNanos() / 1_000_000.0 < committed.localDeadlineMs + 100) delay(20)
                }
                main {
                    for (manager in listOf(host, guest)) {
                        val room = checkNotNull(manager.state.value.room)
                        assertEquals(memberIds, room.members.map { it.id }.toSet())
                        assertEquals("the agreed start must stay", revision, room.playback.revision)
                        assertEquals(checkNotNull(committed.message.serverTimeToExecute), room.playback.executeAtMs, .001)
                        assertNull(manager.state.value.error)
                    }
                    assertTrue(hostPort.playing)
                    assertFalse(guestPort.playing)
                    assertEquals(1, hostPort.plays.value)
                    assertEquals(0, guestPort.plays.value)
                    assertTrue(guest.state.value.audioSuspended)
                }
            } finally { release.complete(Unit) }
        }
    }

    @Test(timeout = 45_000)
    fun guestSourceFailureAfterCommitHoldsTheEntireRoom() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val hostPort = Port()
        val guestPort = Port()
        val host = LanSessionManager(context, http, hostPort, { false }, {})
        val guest = LanSessionManager(context, http, guestPort, { false }, {})
        fun diagnostics(): String = listOf(Triple("host", host, hostPort), Triple("guest", guest, guestPort))
            .joinToString { (name, manager, port) ->
                val state = manager.state.value
                "$name phase=${state.phase} error=${state.error} synced=${state.synced} preparing=${state.preparing} " +
                    "playback=${state.room?.playback} armCount=${port.armCount.value} commitCount=${port.commitCount.value}"
            }
        try {
            main { host.host("Host") }
            val hosting = try {
                withTimeout(15_000) { host.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
            } catch (timeout: TimeoutCancellationException) {
                throw AssertionError("host initial readiness timed out: ${diagnostics()}", timeout)
            }
            main { guest.join("127.0.0.1:${hosting.port}", hosting.room!!.id, "Guest") }
            try {
                withTimeout(15_000) { guest.state.first { it.synced && it.room?.members?.size == 2 && !it.preparing } }
            } catch (timeout: TimeoutCancellationException) {
                throw AssertionError("guest initial readiness timed out: ${diagnostics()}", timeout)
            }
            main { host.requestPlayback("PLAY_PAUSE", song, 0.0) }
            withTimeout(10_000) { hostPort.plays.first { it > 0 }; guestPort.plays.first { it > 0 } }
            val revision = checkNotNull(host.state.value.room).playback.revision
            main {
                assertTrue(hostPort.armCount.value > 0 && guestPort.armCount.value > 0)
                assertTrue(hostPort.commitCount.value > 0 && guestPort.commitCount.value > 0)
                guestPort.reportError("SOURCE")
            }
            withTimeout(5_000) {
                host.state.first { it.error == "SOURCE" && it.room?.playback?.playing == false }
                guest.state.first { it.error == "SOURCE" && it.room?.playback?.playing == false }
            }
            main {
                assertFalse(hostPort.playing)
                assertFalse(guestPort.playing)
                assertTrue(checkNotNull(host.state.value.room).playback.revision > revision)
                assertEquals(2, checkNotNull(host.state.value.room).members.size)
            }
        } finally {
            closePair(host, guest, http)
        }
    }

    @Test fun sleepingHostKeepsTheRoomPlayingAndReportsNaturalEndToGuests() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val hostPort = Port()
        val memberPort = Port()
        val host = LanSessionManager(context, http, hostPort, { false }, {})
        val member = LanSessionManager(context, http, memberPort, { false }, {})
        try {
            main { host.host("Host") }
            val ready = withTimeout(30_000) { host.state.first {
                it.synced && it.room?.playback?.let { plan -> plan.track != null && !plan.preparing } == true
            } }
            main { member.join("127.0.0.1:${ready.port}", ready.room!!.id, "Member") }
            withTimeout(30_000) { member.state.first { it.synced && it.room?.members?.size == 2 } }
            main { host.requestPlayback("TOGGLE", song, 0.0) }
            withTimeout(10_000) { hostPort.plays.first { it == 1 }; memberPort.plays.first { it == 1 } }
            main {
                hostPort.audioFailure("SLEEP_TIMER")
                assertTrue(hostPort.mutedForSleep)
                assertTrue(hostPort.playing)
                hostPort.completed(song, false)
            }
            withTimeout(10_000) {
                memberPort.boundaries.first { it == false }
                hostPort.plays.first { it == 2 }
                memberPort.plays.first { it == 2 }
            }
            main {
                assertTrue(hostPort.mutedForSleep)
                hostPort.completed(null, true)
            }
            withTimeout(10_000) {
                memberPort.boundaries.first { it == true }
                member.state.first { it.room?.playback?.playing == false }
                host.state.first { it.room?.playback?.playing == false }
            }
            main { host.requestPlayback("TOGGLE", song, 0.0) }
            withTimeout(10_000) { hostPort.plays.first { it == 3 } }
            main { assertFalse(hostPort.mutedForSleep) }
        } finally {
            main { member.leave(); host.leave() }
            withTimeout(10_000) { member.state.first { !it.active }; host.state.first { !it.active } }
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test(timeout = 60_000)
    fun sleepingGuestParticipatesInTrackChangesAndRoomResynchronizationWhileMuted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val next = song.copy(stableKey = "netease:124", audioId = "124", name = "Next synthetic track")
        val accepted = setOf(song.stableKey, next.stableKey)
        val hostPort = Port(acceptedTracks = accepted)
        val guestPort = Port(acceptedTracks = accepted)
        val host = LanSessionManager(context, http, hostPort, { false }, {})
        val guest = LanSessionManager(context, http, guestPort, { false }, {})
        try {
            main { host.host("Host") }
            val hosting = withTimeout(15_000) { host.state.first { it.synced && it.room?.playback?.track != null && !it.preparing } }
            main { guest.join("127.0.0.1:${hosting.port}", hosting.room!!.id, "Guest") }
            withTimeout(15_000) { guest.state.first { it.synced && it.room?.members?.size == 2 && !it.preparing } }
            main { host.requestPlayback("PLAY_PAUSE", song, 0.0) }
            withTimeout(10_000) { hostPort.plays.first { it == 1 }; guestPort.plays.first { it == 1 } }
            main {
                guestPort.reportError("SLEEP_TIMER")
                assertTrue(guestPort.mutedForSleep)
                assertTrue(guestPort.playing)
                host.requestPlayback("NEXT", next, 0.0)
            }
            withTimeout(10_000) { hostPort.plays.first { it == 2 }; guestPort.plays.first { it == 2 } }
            val nextRevision = checkNotNull(host.state.value.room).playback.revision
            main {
                assertEquals(next.stableKey, guest.state.value.room?.playback?.track?.stableKey)
                assertTrue(guest.state.value.audioSuspended)
                assertTrue(guestPort.mutedForSleep)
                host.sync()
            }
            withTimeout(10_000) { hostPort.plays.first { it == 3 }; guestPort.plays.first { it == 3 } }
            main {
                assertTrue(checkNotNull(host.state.value.room).playback.revision > nextRevision)
                assertTrue(guest.state.value.audioSuspended)
                assertTrue("sleep timer must keep the fixture output muted", guestPort.mutedForSleep)
                assertTrue(hostPort.playing)
                assertTrue(guestPort.playing)
                assertEquals(3, guestPort.armCount.value)
                assertEquals(3, guestPort.commitCount.value)
                assertNull(host.state.value.error)
                assertNull(guest.state.value.error)
            }
        } finally {
            closePair(host, guest, http)
        }
    }

    @Test fun hostSurfacesProviderTimeoutImmediatelyAndCanRetry() = runBlocking {
        val http = OkHttpClient()
        val port = Port().apply { resolve = { withTimeout(50) { awaitCancellation() } } }
        val host = LanSessionManager(InstrumentationRegistry.getInstrumentation().targetContext, http, port, { false }, {})
        try {
            main { host.host("Host") }
            val failure = withTimeout(10_000) { host.state.first { it.error == "LOAD_TIMEOUT" } }
            assertTrue(failure.active)
            assertFalse(failure.preparing)
            main {
                port.resolve = { LanPreparedSource(it, stream) }
                host.requestPlayback("PLAY_PAUSE", song, 0.0)
            }
            withTimeout(10_000) { port.plays.first { it > 0 } }
            assertNull(host.state.value.error)
        } finally {
            main { host.leave() }
            withTimeout(10_000) { host.state.first { !it.active } }
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }
    @Test(timeout = 45_000)
    fun aHostCanResumeImmediatelyAfterAnAudioInterruptionBeforeItsPauseReplyArrives() = runBlocking {
        withPreparedSessionPair { host, guest, hostPort, guestPort ->
            main { host.requestPlayback("PLAY_PAUSE", song, 0.0) }
            withTimeout(10_000) { hostPort.plays.first { it == 1 }; guestPort.plays.first { it == 1 } }

            main {
                assertTrue(host.state.value.room?.playback?.playing == true)
                hostPort.audioFailure("AUDIO_SUSPENDED")
                assertTrue(host.state.value.audioSuspended)
                host.requestPlayback("PLAY_PAUSE", song, 0.0)
            }

            val resumed = withTimeoutOrNull(10_000) {
                hostPort.plays.first { it == 2 }
                guestPort.plays.first { it == 2 }
            }
            main {
                assertNotNull("immediate host resume must restart both outputs: host=${host.state.value}, " +
                    "guest=${guest.state.value}, hostPlays=${hostPort.plays.value}, guestPlays=${guestPort.plays.value}", resumed)
                assertTrue(hostPort.playing)
                assertTrue(guestPort.playing)
                assertFalse(host.state.value.audioSuspended)
                assertFalse(guest.state.value.audioSuspended)
            }
        }
    }

    @Test fun systemAudioInterruptionsPreserveTheRoomAndResumeOnlyAfterLocalInput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val hostPort = Port()
        val guestPort = Port()
        val host = LanSessionManager(context, http, hostPort, { false }, {},
            loadPermissions = { LanPermissions(playPause = false) })
        val guest = LanSessionManager(context, http, guestPort, { false }, {})
        suspend fun <T> awaitPhase(phase: String, timeoutMs: Long, block: suspend () -> T): T = try {
            withTimeout(timeoutMs) { block() }
        } catch (timeout: TimeoutCancellationException) {
            val diagnostic = withContext(NonCancellable + Dispatchers.Main) {
                "phase=$phase host=${host.state.value} guest=${guest.state.value} " +
                    "hostPort(plays=${hostPort.plays.value},playing=${hostPort.playing},position=${hostPort.position}," +
                    "arms=${hostPort.armCount.value},commits=${hostPort.commitCount.value},ended=${hostPort.ended}) " +
                    "guestPort(plays=${guestPort.plays.value},playing=${guestPort.playing},position=${guestPort.position}," +
                    "arms=${guestPort.armCount.value},commits=${guestPort.commitCount.value},ended=${guestPort.ended})"
            }
            throw AssertionError(diagnostic).also { it.initCause(timeout) }
        }
        try {
            main { host.host("Host") }
            val hosting = awaitPhase("host-initial-preparation", 30_000) {
                host.state.first { state ->
                    val playback = state.room?.playback
                    state.synced && playback?.track?.stableKey == song.stableKey && !playback.preparing
                }
            }
            val roomId = checkNotNull(hosting.room).id
            main { guest.join("127.0.0.1:${hosting.port}", roomId, "Member") }
            awaitPhase("guest-join-and-clock-sync", 30_000) { guest.state.first { it.synced && it.room?.members?.size == 2 } }
            main {
                hostPort.audioFailure("AUDIO_SUSPENDED")
                guestPort.audioFailure("AUDIO_SUSPENDED")
                host.setVolume(.4f)
            }
            awaitPhase("volume-after-paused-interruptions", 5_000) { guestPort.gain.first { it == .4f } }
            assertFalse(host.state.value.audioSuspended)
            assertFalse(guest.state.value.audioSuspended)
            main { host.requestPlayback("PLAY_PAUSE", song, 0.0) }
            awaitPhase("initial-play-count-1", 10_000) { hostPort.plays.first { it == 1 }; guestPort.plays.first { it == 1 } }

            main {
                guestPort.audioFailure("AUDIO_SUSPENDED")
                guestPort.audioFailure("AUDIO_SUSPENDED")
            }
            awaitPhase("guest-audio-suspended", 5_000) { guest.state.first { it.synced && it.audioSuspended } }
            main {
                assertTrue(hostPort.playing)
                assertFalse(guestPort.playing)
                guestPort.playbackRefilled(stream.mediaId)
                host.requestPlayback("PAUSE", song, 0.0)
            }
            awaitPhase("host-pause-after-guest-interruption", 5_000) { guest.state.first { it.room?.playback?.playing == false } }
            main { host.requestPlayback("PLAY_PAUSE", song, 0.0) }
            awaitPhase("host-resumes-while-guest-waits-for-local-input", 10_000) {
                hostPort.plays.first { it == 2 }
                host.awaitPlayingRoom()
                guest.awaitPlayingRoom()
            }
            main {
                assertTrue(hostPort.playing)
                assertFalse(guestPort.playing)
                assertEquals(2, hostPort.plays.value)
                assertEquals(1, guestPort.plays.value)
                assertTrue(guest.state.value.audioSuspended)
                assertNull(host.state.value.error)
                assertNull(guest.state.value.error)
            }
            val withoutGuestRevision = checkNotNull(host.state.value.room).playback.revision
            main { guest.sync() }
            awaitPhase("guest-local-sync-brings-both-together", 10_000) { hostPort.plays.first { it == 3 }; guestPort.plays.first { it == 2 } }
            main {
                assertEquals(hostPort.position, guestPort.position, .001)
                assertTrue(checkNotNull(host.state.value.room).playback.revision > withoutGuestRevision)
                assertFalse(guest.state.value.audioSuspended)
            }

            main { hostPort.audioFailure("AUDIO_SUSPENDED") }
            awaitPhase("host-interruption-pauses-guest", 10_000) {
                guest.state.first { it.synced && it.room?.playback?.playing == false }
                while (withContext(Dispatchers.Main) { guestPort.playing }) delay(20)
            }
            assertTrue(host.state.value.audioSuspended)
            assertEquals(roomId, checkNotNull(guest.state.value.room).id)
            assertEquals(2, checkNotNull(host.state.value.room).members.size)
            main { host.requestPlayback("PLAY_PAUSE", song, 0.0) }
            awaitPhase("host-local-resume-starts-both", 10_000) { hostPort.plays.first { it == 4 }; guestPort.plays.first { it == 3 } }
            assertFalse(host.state.value.audioSuspended)
        } finally {
            main { guest.leave(); host.leave() }
            awaitPhase("teardown-both-inactive", 10_000) { guest.state.first { !it.active }; host.state.first { !it.active } }
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }
    @Test fun hostAndMemberConvergeEnforcePermissionsAndReleaseResources() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val hostPort = Port().apply { position = 31.0 }
        val memberPort = Port()
        val host = LanSessionManager(context, http, hostPort, { false }, {},
            loadPermissions = { LanPermissions(playPause = false, seek = false) })
        val member = LanSessionManager(context, http, memberPort, { false }, {})
        try {
            main { host.host("Host") }
            val hosting = withTimeout(30000) { host.state.first { it.synced && it.room != null } }
            main { member.join("127.0.0.1:${hosting.port}", hosting.room!!.id, "Member") }
            withTimeout(30000) { member.state.first { it.synced && it.room?.members?.size == 2 } }
            val prepared = withTimeout(15000) { member.state.mapNotNull { it.room?.playback }.first {
                it.track?.stableKey == song.stableKey && !it.preparing
            } }
            assertFalse(prepared.playing)
            assertEquals(31.0, prepared.positionSeconds, .001)
            assertEquals(0, hostPort.plays.value)
            assertEquals(0, memberPort.plays.value)
            main { memberPort.playbackRefilled(stream.mediaId) }
            main { host.requestPlayback("PLAY_PAUSE", song, 31.0) }
            withTimeout(15000) { hostPort.plays.first { it > 0 }; memberPort.plays.first { it > 0 } }
            val playing = withTimeout(5000) { member.state.first { it.room?.playback?.playing == true } }
            val previousRevision = checkNotNull(playing.room).playback.revision
            val guestPlays = memberPort.plays.value
            val hostPlays = hostPort.plays.value
            main {
                hostPort.playbackRefilled(stream.mediaId)
                memberPort.playbackRefilled("previous-media")
            }
            assertNull(withTimeoutOrNull(2_500) { memberPort.plays.first { it > guestPlays } })
            main {
                memberPort.playing = false
                memberPort.position = 19.0
                memberPort.playbackRefilled(stream.mediaId)
            }
            withTimeout(10_000) { memberPort.plays.first { it > guestPlays }; hostPort.plays.first { it > hostPlays } }
            main {
                assertTrue("room must prepare every member at its current position", memberPort.position > 31.0)
                assertEquals(hostPort.position, memberPort.position, .001)
                assertTrue(member.state.value.room!!.playback.revision > previousRevision)
            }
            val guestRefillRevision = checkNotNull(member.state.value.room).playback.revision
            val memberPlaysAfterRefill = memberPort.plays.value
            val hostPlaysAfterRefill = hostPort.plays.value
            main {
                hostPort.playing = false
                hostPort.playbackRefilled(stream.mediaId)
            }
            withTimeout(10_000) {
                hostPort.plays.first { it > hostPlaysAfterRefill }
                memberPort.plays.first { it > memberPlaysAfterRefill }
            }
            val refillRevision = checkNotNull(host.state.value.room).playback.revision
            assertTrue(refillRevision > guestRefillRevision)
            main { member.requestPlayback("SEEK", song, 10.0) }
            withTimeout(5000) { member.state.first { it.error == "DENIED" } }
            assertEquals(refillRevision, member.state.value.room!!.playback.revision)
            main { host.setPermissions(LanPermissions(playPause = true, seek = true)) }
            withTimeout(5000) { member.state.first { it.room?.permissions?.seek == true } }
            main { member.requestPlayback("SEEK", song, 10.0) }
            withTimeout(10000) { member.state.first { (it.room?.playback?.revision ?: 0) > refillRevision } }
            main { host.setVolume(.5f) }
            withTimeout(5000) { memberPort.gain.first { it == .5f } }
            main { host.setVolume(.4f, member.state.value.selfId) }
            withTimeout(5000) { memberPort.gain.first { kotlin.math.abs(it - .4f) < .001f } }
            main { member.nudge(50) }
            assertEquals(50, member.state.value.nudgeMs)
        } finally {
            main { member.leave(); host.leave() }
            withTimeout(10000) { member.state.first { !it.active }; host.state.first { !it.active } }
            assertTrue(memberPort.ended); assertTrue(hostPort.ended)
            http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll()
        }
    }

    @Test fun memberVolumeAccessFollowsLiveGrantsAndKeepsDeviceLevelsSeparate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val hostPort = Port()
        val memberPort = Port()
        val otherPort = Port()
        val host = LanSessionManager(context, http, hostPort, { false }, {})
        val member = LanSessionManager(context, http, memberPort, { false }, {})
        val other = LanSessionManager(context, http, otherPort, { false }, {})
        val sessions = listOf(host, member, other)
        try {
            main { host.host("Host") }
            val hosting = withTimeout(30_000) { host.state.first { it.synced && it.room != null } }
            val hostId = checkNotNull(hosting.selfId)
            val roomId = checkNotNull(hosting.room).id
            val address = "127.0.0.1:${hosting.port}"
            main { member.join(address, roomId, "Member"); other.join(address, roomId, "Other") }
            withTimeout(30_000) {
                for (session in sessions) session.state.first { it.synced && it.room?.members?.size == 3 }
            }
            val memberId = checkNotNull(member.state.value.selfId)
            val otherId = checkNotNull(other.state.value.selfId)

            suspend fun awaitVolumes(group: Float, hostGain: Float, memberGain: Float, otherGain: Float) {
                val levels = mapOf(hostId to hostGain, memberId to memberGain, otherId to otherGain)
                withTimeout(10_000) {
                    for (session in sessions) session.state.mapNotNull { it.room }.first { room ->
                        room.volume == group && room.members.associate { it.id to it.volume } == levels
                    }
                    hostPort.gain.first { it == hostGain }
                    memberPort.gain.first { it == memberGain }
                    otherPort.gain.first { it == otherGain }
                }
            }
            suspend fun expectDenied(target: String?) {
                main {
                    member.clearError()
                    member.setVolume(.9f, target)
                }
                withTimeout(5_000) { member.state.first { it.error == "DENIED" } }
            }
            suspend fun grantVolume(enabled: Boolean) {
                main { host.setPermissions(checkNotNull(host.state.value.room).permissions.copy(volume = enabled)) }
                withTimeout(5_000) { member.state.first { it.room?.permissions?.volume == enabled } }
            }

            assertFalse(checkNotNull(member.state.value.room).permissions.volume)
            main { host.setVolume(.5f) }
            awaitVolumes(.5f, .5f, .5f, .5f)
            expectDenied(null)
            expectDenied(hostId)
            main { member.setVolume(.25f, memberId) }
            awaitVolumes(.5f, .5f, .25f, .5f)

            grantVolume(true)
            main { member.setVolume(.75f) }
            awaitVolumes(.75f, .75f, .75f, .75f)
            main { member.setVolume(.4f, hostId) }
            awaitVolumes(.75f, .4f, .75f, .75f)
            expectDenied(otherId)

            grantVolume(false)
            expectDenied(null)
            expectDenied(hostId)
            main { member.setVolume(.3f, memberId) }
            awaitVolumes(.75f, .4f, .3f, .75f)
        } finally {
            main { other.leave(); member.leave(); host.leave() }
            withTimeout(10_000) { for (session in sessions) session.state.first { !it.active } }
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test fun lateCoverReachesPlayingMemberAndLateJoinerThroughAuthorizedHttp() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val http = OkHttpClient()
        val hostPort = Port(initiallyPlaying = true)
        val memberPort = Port()
        val latePort = Port()
        val host = LanSessionManager(context, http, hostPort, { false }, {})
        val member = LanSessionManager(context, http, memberPort, { false }, {})
        val late = LanSessionManager(context, http, latePort, { false }, {})
        val directory = File(context.cacheDir, "lan-cover-test-${UUID.randomUUID()}")
        try {
            main { host.host("Host") }
            val hosting = withTimeout(30_000) { host.state.first { it.synced && it.room != null } }
            val roomId = checkNotNull(hosting.room).id
            val address = "127.0.0.1:${hosting.port}"
            main { member.join(address, roomId, "Member") }
            withTimeout(15_000) { memberPort.plays.first { it > 0 } }

            val initial = LanSharedPresentation(song.name, song.artist, "",
                lyrics = listOf(LanSharedLyricLine("Opening line", 0, 1500)))
            main { hostPort.presentationUpdates.value = initial }
            withTimeout(15_000) { memberPort.receivedPresentation.first { it == initial } }

            val coverBytes = coverPng()
            val (source, digest) = LanReadableMedia.fingerprint { coverBytes.inputStream() }
            val cover = LanFileResource(UUID.randomUUID().toString(), digest, source.byteLength, "image/png")
            val updated = initial.copy(cover = cover)
            main {
                checkNotNull(hostPort.mediaServer).publishBorrowed(cover.mediaId, source, cover.mimeType)
                hostPort.presentationUpdates.value = updated
            }
            suspend fun verifyCover(port: Port) = withTimeout(15_000) {
                port.receivedPresentation.first { it == updated }
                assertArrayEquals(coverBytes, fetchCover(http, port.endpoint.await(), cover, directory))
            }
            verifyCover(memberPort)
            main { late.join(address, roomId, "Late") }
            verifyCover(latePort)
        } finally {
            main { late.leave(); member.leave(); host.leave() }
            withTimeout(10_000) {
                for (session in listOf(late, member, host)) session.state.first { !it.active }
            }
            directory.deleteRecursively()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    private suspend fun fetchCover(http: OkHttpClient, endpoint: MediaEndpoint, cover: LanFileResource, directory: File): ByteArray {
        val file = LanMediaDownload(http).fetchResource(endpoint.url, endpoint.port, endpoint.token,
            cover, directory, LanPresentationCodec.MAX_BYTES)
        return try { withContext(Dispatchers.IO) { file.readBytes() } } finally { file.delete() }
    }

    private fun coverPng(): ByteArray {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLUE)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
