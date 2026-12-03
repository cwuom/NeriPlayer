package moe.ouom.neriplayer.lanltw

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import moe.ouom.neriplayer.lanltw.transport.LanWebSocketClient
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanQueueSessionDeviceTest {
    private class Port(private val initial: LanQueueState, clock: LanClock) : LanSessionTestAudioPort(clock), LanPlaybackPort {
        val queue = MutableStateFlow(initial)
        val playing = MutableStateFlow(false)
        val prepared = MutableStateFlow<String?>(null)
        val results = MutableStateFlow<List<LanQueueEditResult>>(emptyList())
        var beforeWelcomeApplied: (() -> Unit)? = null
        var beforeQueueAccepted: ((LanQueueState) -> Unit)? = null
        var pauseCalls = 0
            private set
        private var incoming: LanStreamResource? = null
        private var position = 37.25
        private var command: (LanQueueEdit) -> Unit = {}
        override val preparedMediaId: String? get() = incoming?.mediaId.takeIf { prepared.value != null }
        override fun currentQueue() = initial
        override fun mediaEndpoint(controlUrl: String, port: Int, token: String) {
            val before = beforeWelcomeApplied
            beforeWelcomeApplied = null
            before?.invoke()
        }
        override fun sharedQueue(queue: LanQueueState) {
            val before = beforeQueueAccepted
            beforeQueueAccepted = null
            before?.invoke(queue)
            this.queue.value = queue
            if (queue.entries.isEmpty()) { incoming = null; prepared.value = null; position = 0.0 }
        }
        override fun watchQueueCommands(handler: (LanQueueEdit) -> Unit) { command = handler }
        override fun queueEditResult(result: LanQueueEditResult) { results.value += result }
        fun edit(edit: LanQueueEdit) { command(edit.copy(baseRevision = queue.value.revision)) }
        suspend fun awaitResult(requestId: String): LanQueueEditResult = withTimeout(10_000) {
            results.first { received -> received.any { it.requestId == requestId } }.single { it.requestId == requestId }
        }
        override fun currentTrack() = queue.value.entries.firstOrNull { it.id == queue.value.currentId }?.track
        override fun positionSeconds() = position
        override fun isPlaying() = playing.value
        override fun supported() = true
        override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean) =
            LanPreparedSource(track, LanStreamResource(UUID.randomUUID().toString(), "audio/mpeg"))
        override fun sharedStreamResource(track: ListenTogetherTrack, resource: LanStreamResource?) { incoming = resource }
        override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
            pause()
            position = positionSeconds
            prepared.value = track.stableKey.takeIf { incoming != null }
            return prepared.value != null
        }
        override fun ready(track: ListenTogetherTrack) = prepared.value == track.stableKey && incoming != null
        override fun play() { playing.value = true }
        override fun pause() { pauseCalls++; playing.value = false }
        override fun seek(positionSeconds: Double) { position = positionSeconds }
        override fun playFixture() = play()
        override fun pauseFixture() = pause()
        override fun seekFixture(position: Double) = seek(position)
        override suspend fun setMediaVolume(value: Float) = Unit
        override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) = Unit
        override fun end() { command = {}; pause(); incoming = null; prepared.value = null }
    }

    private class PairSession(initial: LanQueueState) {
        val http = OkHttpClient()
        val clock = LanClock { SystemClock.elapsedRealtimeNanos() / 1_000_000.0 }
        val hostPort = Port(initial, clock)
        val guestPort = Port(LanQueueState(), clock)
        private val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = LanSessionManager(context, http, hostPort, { false }, {}, clock = clock)
        val guest = LanSessionManager(context, http, guestPort, { false }, {}, clock = clock)

        suspend fun start() {
            main { host.host("Queue host") }
            val hosting = withTimeout(25_000) { host.state.first {
                it.synced && it.room?.queue?.entries?.size == hostPort.queue.value.entries.size &&
                    it.room?.playback?.track != null && !it.preparing
            } }
            main { guest.join("127.0.0.1:${hosting.port}", requireNotNull(hosting.room).id, "Queue member") }
            withTimeout(25_000) { guest.state.first { it.synced && it.room?.members?.size == 2 && it.room?.queue != null && !it.preparing } }
            withTimeout(10_000) { guestPort.prepared.first { it != null } }
            assertSameQueue()
        }

        suspend fun edit(port: Port, edit: LanQueueEdit, startsPlayback: Boolean = false) {
            val before = requireNotNull(host.state.value.room).queue!!.revision
            val audio = requireNotNull(host.state.value.room).playback.revision
            main { port.edit(edit) }
            withTimeout(20_000) {
                host.state.first { (it.room?.queue?.revision ?: -1) > before }
                guest.state.first { (it.room?.queue?.revision ?: -1) > before }
            }
            if (startsPlayback) {
                withTimeout(15_000) {
                    host.state.first { it.room?.playback?.let { plan -> plan.revision > audio && plan.playing && !plan.preparing } == true }
                    guest.state.first { it.room?.playback?.let { plan -> plan.revision > audio && plan.playing && !plan.preparing } == true }
                    hostPort.playing.first { it }; guestPort.playing.first { it }
                }
            }
            assertSameQueue()
        }

        fun assertSameQueue() = main {
            val queue = requireNotNull(host.state.value.room?.queue)
            assertEquals(queue, guest.state.value.room?.queue)
            assertEquals(queue, hostPort.queue.value)
            assertEquals(queue, guestPort.queue.value)
        }

        suspend fun close() {
            main { guest.leave(); host.leave() }
            try {
                withTimeout(10_000) { guest.state.first { !it.active }; host.state.first { !it.active } }
            } finally { http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll() }
        }
    }

    @Test(timeout = 30_000)
    fun aPlaylistSelectedDuringInitialAcknowledgementUsesTheConfirmedQueueRevision() = runBlocking {
        val pair = PairSession(initialQueue(listOf(track(1)), 0))
        try {
            main {
                pair.hostPort.beforeQueueAccepted = { acknowledged ->
                    assertEquals(1L, acknowledged.revision)
                    assertEquals(0L, pair.hostPort.queue.value.revision)
                    pair.hostPort.edit(LanQueueEdit("REPLACE", tracks = listOf(track(2)), currentIndex = 0))
                    pair.hostPort.edit(LanQueueEdit("REPLACE", tracks = listOf(track(3)), currentIndex = 0))
                }
                pair.host.host("Host")
            }
            withTimeout(15_000) { pair.host.state.first {
                it.room?.playback?.let { plan -> plan.track?.stableKey == "netease:3" && plan.playing && !plan.preparing } == true
            } }
            main {
                assertEquals("netease:3", pair.hostPort.prepared.value)
                assertEquals(listOf("netease:3"), pair.host.state.value.room?.queue?.entries?.map { it.track.stableKey })
                assertNull(pair.host.state.value.error)
            }
        } finally { pair.close() }
    }

    @Test(timeout = 30_000)
    fun aRejectedInitialQueueDoesNotOverrideTheNextPlaylistWithItsOldTrack() = runBlocking {
        val pair = PairSession(initialQueue(listOf(track(1), track(2).copy(artist = "x".repeat(513))), 0))
        try {
            main { pair.host.host("Host") }
            withTimeout(10_000) { pair.host.state.first { it.error == "QUEUE_SOURCE" && it.synced } }
            main { pair.hostPort.edit(LanQueueEdit("REPLACE", tracks = listOf(track(3)), currentIndex = 0)) }
            withTimeout(10_000) { pair.host.state.first {
                it.room?.playback?.let { plan -> plan.track?.stableKey == "netease:3" && plan.playing && !plan.preparing } == true
            } }
            main {
                assertEquals("netease:3", pair.hostPort.prepared.value)
                assertEquals(listOf("netease:3"), pair.host.state.value.room?.queue?.entries?.map { it.track.stableKey })
                assertNull(pair.host.state.value.error)
            }
        } finally { pair.close() }
    }

    @Test(timeout = 30_000)
    fun reconnectingBeforeInitialUploadRestoresTheQueueAndPausedPlayback() =
        assertInitialPlaybackRecovers(disconnectAfterUpload = false)

    @Test(timeout = 30_000)
    fun reconnectingAfterInitialUploadKeepsTheConfirmedQueueAndStartsPausedPlayback() =
        assertInitialPlaybackRecovers(disconnectAfterUpload = true)

    private fun assertInitialPlaybackRecovers(disconnectAfterUpload: Boolean) = runBlocking {
        val pair = PairSession(initialQueue((1..3).map(::track), 1))
        try {
            main {
                if (disconnectAfterUpload) {
                    pair.hostPort.beforeQueueAccepted = { accepted ->
                        assertEquals(1L, accepted.revision)
                        cancelHostSocket(pair.host)
                    }
                } else {
                    pair.hostPort.beforeWelcomeApplied = { cancelHostSocket(pair.host) }
                }
                pair.host.host("Host")
            }
            val lost = withTimeout(8_000) { pair.host.state.first { it.phase == "RECONNECTING" } }
            val recovered = withTimeout(15_000) {
                pair.host.state.first {
                    it.synced && it.selfId != lost.selfId && it.room?.playback?.track != null && !it.preparing
                }
            }
            val room = requireNotNull(recovered.room)
            val queue = requireNotNull(room.queue)
            assertEquals(lost.room?.id, room.id)
            assertEquals(1L, queue.revision)
            assertEquals(listOf("netease:1", "netease:2", "netease:3"), queue.entries.map { it.track.stableKey })
            assertEquals(queue.entries[1].id, queue.currentId)
            assertEquals("netease:2", room.playback.track?.stableKey)
            assertEquals(37.25, room.playback.positionSeconds, 0.0)
            assertFalse(room.playback.playing)
            assertNull(recovered.error)
        } finally { pair.close() }
    }

    @Test(timeout = 45_000)
    fun rejectingAMembersPrivateSourceKeepsTheCurrentSharedPlaybackRunning() = runBlocking {
        val pair = PairSession(initialQueue(listOf(track(1), track(2)), 0))
        try {
            pair.start()
            val selected = requireNotNull(pair.host.state.value.room?.queue).currentId
            pair.edit(pair.guestPort, LanQueueEdit("SELECT", targetId = selected), startsPlayback = true)
            val before = requireNotNull(pair.host.state.value.room)
            val prepared = pair.guestPort.prepared.value
            val privateTrack = ListenTogetherTrack("local:private", "local", "private", name = "Local song", artist = "Test")

            main { pair.guestPort.edit(LanQueueEdit("INSERT", tracks = listOf(privateTrack))) }
            withTimeout(10_000) { pair.guest.state.first { it.error in setOf("SOURCE", "QUEUE_SOURCE") } }

            main {
                assertTrue("a rejected queue insert must keep the member audio playing", pair.guestPort.playing.value)
                assertTrue(pair.hostPort.playing.value)
                assertEquals("QUEUE_SOURCE", pair.guest.state.value.error)
                assertNull(pair.host.state.value.error)
                assertEquals(before.queue, pair.guest.state.value.room?.queue)
                assertEquals(before.playback.revision, pair.guest.state.value.room?.playback?.revision)
                assertTrue(pair.guest.state.value.room?.playback?.playing == true)
                assertEquals(prepared, pair.guestPort.prepared.value)
                assertFalse(pair.guest.state.value.preparing)
            }
            pair.assertSameQueue()
        } finally { pair.close() }
    }

    @Test(timeout = 120_000)
    fun simultaneousMovesAcknowledgeTheirRequestersAndConvergeEvenWhenOneMemberIsDenied() = runBlocking {
        val pair = PairSession(initialQueue((1..4).map(::track), 1))
        try {
            pair.start()
            val initial = requireNotNull(pair.host.state.value.room?.queue)
            val audioRevision = requireNotNull(pair.host.state.value.room).playback.revision
            val hostRequest = "host_front_${UUID.randomUUID()}"
            val guestRequest = "guest_front_${UUID.randomUUID()}"
            val hostTarget = initial.entries[2].id
            val guestTarget = initial.entries[3].id
            main {
                pair.hostPort.edit(LanQueueEdit("MOVE", targetId = hostTarget, placement = "prepend", requestId = hostRequest))
                pair.guestPort.edit(LanQueueEdit("MOVE", targetId = guestTarget, placement = "prepend", requestId = guestRequest))
            }
            val hostAccepted = pair.hostPort.awaitResult(hostRequest)
            val guestAccepted = pair.guestPort.awaitResult(guestRequest)
            assertNull(hostAccepted.code)
            assertNull(guestAccepted.code)
            assertEquals(listOf(initial.revision + 1, initial.revision + 2),
                listOf(hostAccepted.revision, guestAccepted.revision).sorted())
            withTimeout(10_000) {
                pair.host.state.first { (it.room?.queue?.revision ?: -1) >= initial.revision + 2 }
                pair.guest.state.first { (it.room?.queue?.revision ?: -1) >= initial.revision + 2 }
            }
            pair.assertSameQueue()
            main {
                val queue = requireNotNull(pair.host.state.value.room?.queue)
                assertEquals(setOf(hostTarget, guestTarget), queue.entries.take(2).map { it.id }.toSet())
                assertEquals(initial.entries.take(2).map { it.id }, queue.entries.drop(2).map { it.id })
                assertEquals(initial.currentId, queue.currentId)
                assertEquals(audioRevision, pair.host.state.value.room?.playback?.revision)
                assertTrue(pair.hostPort.results.value.none { it.requestId == guestRequest })
                assertTrue(pair.guestPort.results.value.none { it.requestId == hostRequest })
                pair.host.setPermissions(LanPermissions(seek = false))
            }
            withTimeout(5_000) { pair.guest.state.first { it.room?.permissions?.seek == false } }
            val confirmed = requireNotNull(pair.host.state.value.room?.queue)
            val allowedRequest = "host_end_${UUID.randomUUID()}"
            val deniedRequest = "guest_denied_${UUID.randomUUID()}"
            val allowedTarget = initial.entries.first().id
            main {
                pair.hostPort.edit(LanQueueEdit("MOVE", targetId = allowedTarget, placement = "end", requestId = allowedRequest))
                pair.guestPort.edit(LanQueueEdit("MOVE", targetId = initial.currentId, placement = "prepend", requestId = deniedRequest))
            }
            val allowed = pair.hostPort.awaitResult(allowedRequest)
            val denied = pair.guestPort.awaitResult(deniedRequest)
            assertNull(allowed.code)
            assertEquals(confirmed.revision + 1, allowed.revision)
            assertEquals("DENIED", denied.code)
            assertTrue(denied.revision in confirmed.revision..allowed.revision)
            withTimeout(10_000) {
                pair.host.state.first { it.room?.queue?.revision == allowed.revision }
                pair.guest.state.first { it.room?.queue?.revision == allowed.revision && it.error == "DENIED" }
            }
            pair.assertSameQueue()
            main {
                val queue = requireNotNull(pair.host.state.value.room?.queue)
                val expected = confirmed.entries.filterNot { it.id == allowedTarget }.map { it.id } + allowedTarget
                assertEquals(expected, queue.entries.map { it.id })
                assertEquals(initial.currentId, queue.currentId)
                assertEquals(audioRevision, pair.host.state.value.room?.playback?.revision)
                assertEquals(audioRevision, pair.guest.state.value.room?.playback?.revision)
                assertEquals(setOf(hostRequest, allowedRequest), pair.hostPort.results.value.map { it.requestId }.toSet())
                assertEquals(setOf(guestRequest, deniedRequest), pair.guestPort.results.value.map { it.requestId }.toSet())
                assertEquals(2, pair.hostPort.results.value.size)
                assertEquals(2, pair.guestPort.results.value.size)
                assertNull(pair.host.state.value.error)
            }
        } finally { pair.close() }
    }

    @Test(timeout = 120_000)
    fun memberPlaylistChangesAndQueueEditsStayConsistentAndHonorRevokedPermissions() = runBlocking {
        val pair = PairSession(initialQueue((1..4).map(::track), 1))
        try {
            pair.start()
            main {
                assertEquals(37.25, requireNotNull(pair.host.state.value.room).playback.positionSeconds, 0.0)
                assertFalse(pair.hostPort.playing.value)
            }
            pair.edit(pair.guestPort, LanQueueEdit("REPLACE", tracks = (10..12).map(::track), currentIndex = 1), startsPlayback = true)
            var queue = requireNotNull(pair.host.state.value.room?.queue)
            assertEquals(listOf("netease:10", "netease:11", "netease:12"), queue.entries.map { it.track.stableKey })
            pair.edit(pair.guestPort, LanQueueEdit("SELECT", targetId = queue.entries.last().id), startsPlayback = true)
            val audioRevision = requireNotNull(pair.host.state.value.room).playback.revision
            queue = requireNotNull(pair.host.state.value.room?.queue)
            pair.edit(pair.guestPort, LanQueueEdit("MOVE", targetId = queue.entries.first().id,
                anchorId = queue.entries.last().id, placement = "after"))
            pair.edit(pair.guestPort, LanQueueEdit("INSERT", tracks = listOf(track(13)), placement = "next"))
            queue = requireNotNull(pair.host.state.value.room?.queue)
            pair.edit(pair.guestPort, LanQueueEdit("REMOVE", ids = listOf(queue.entries.first { it.id != queue.currentId }.id)))
            pair.edit(pair.guestPort, LanQueueEdit("MODE", repeatMode = 2, shuffleEnabled = true))
            pair.edit(pair.guestPort, LanQueueEdit("MODE", shuffleEnabled = false))
            main {
                assertEquals(audioRevision, requireNotNull(pair.host.state.value.room).playback.revision)
                assertEquals(audioRevision, requireNotNull(pair.guest.state.value.room).playback.revision)
                assertTrue(pair.hostPort.playing.value && pair.guestPort.playing.value)
            }

            main { pair.host.setPermissions(LanPermissions(seek = false)) }
            withTimeout(5_000) { pair.guest.state.first { it.room?.permissions?.seek == false } }
            val frozen = requireNotNull(pair.host.state.value.room?.queue)
            main { pair.guestPort.edit(LanQueueEdit("REMOVE", ids = frozen.entries.map { it.id })) }
            withTimeout(5_000) { pair.guest.state.first { it.error == "DENIED" } }
            main {
                assertEquals(frozen, pair.host.state.value.room?.queue)
                assertEquals(frozen, pair.guest.state.value.room?.queue)
                assertEquals(audioRevision, requireNotNull(pair.host.state.value.room).playback.revision)
            }
            val hostPauses = pair.hostPort.pauseCalls
            val guestPauses = pair.guestPort.pauseCalls
            pair.edit(pair.hostPort, LanQueueEdit("REMOVE", ids = frozen.entries.map { it.id }))
            withTimeout(5_000) {
                pair.host.state.first { it.room?.playback?.track == null && !it.preparing }
                pair.guest.state.first { it.room?.playback?.track == null && !it.preparing }
                pair.hostPort.playing.first { !it }; pair.guestPort.playing.first { !it }
            }
            main {
                assertTrue(pair.hostPort.pauseCalls > hostPauses)
                assertTrue(pair.guestPort.pauseCalls > guestPauses)
                assertTrue(pair.hostPort.queue.value.entries.isEmpty())
                assertTrue(pair.guestPort.queue.value.entries.isEmpty())
            }
        } finally { pair.close() }
    }

    @Test(timeout = 120_000)
    fun twoThousandUnicodeTracksCompleteUploadAndSnapshotHandshakeWithoutRateLimitOrReadinessFailure() = runBlocking {
        val tracks = (1..2000).map { id -> track(id).copy(name = "曲".repeat(128) + id,
            artist = "人".repeat(64), album = "专".repeat(64)) }
        val pair = PairSession(initialQueue(tracks, 1573))
        try {
            pair.start()
            main {
                for (manager in listOf(pair.host, pair.guest)) {
                    val state = manager.state.value
                    assertEquals("CONNECTED", state.phase)
                    assertNull(state.error)
                    assertEquals(2000, state.room?.queue?.entries?.size)
                    assertEquals("netease:1574", state.room?.playback?.track?.stableKey)
                }
            }
            val queue = requireNotNull(pair.host.state.value.room?.queue)
            val audio = requireNotNull(pair.host.state.value.room).playback.revision
            val reversed = queue.entries.map { it.id }.reversed()
            pair.edit(pair.guestPort, LanQueueEdit("REORDER", ids = reversed))
            main {
                assertEquals(audio, requireNotNull(pair.host.state.value.room).playback.revision)
                assertEquals(reversed, pair.host.state.value.room?.queue?.entries?.map { it.id })
                assertEquals(queue.currentId, pair.guest.state.value.room?.queue?.currentId)
                pair.host.requestPlayback("PLAY_PAUSE", null, 0.0)
            }
            withTimeout(15_000) { pair.hostPort.playing.first { it }; pair.guestPort.playing.first { it } }
            main {
                assertNull(pair.host.state.value.error)
                assertNull(pair.guest.state.value.error)
                assertTrue(pair.hostPort.commitCount.value > 0 && pair.guestPort.commitCount.value > 0)
            }
        } finally { pair.close() }
    }

    companion object {
        private fun main(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
        private fun cancelHostSocket(manager: LanSessionManager) {
            val client = LanSessionManager::class.java.getDeclaredField("client").apply { isAccessible = true }.get(manager)
            val socket = LanWebSocketClient::class.java.getDeclaredField("socket").apply { isAccessible = true }.get(client) as WebSocket
            socket.cancel()
        }
        private fun track(id: Int) = ListenTogetherTrack("netease:$id", "netease", "$id", name = "Song $id", artist = "Artist", durationMs = 180_000)
        private fun initialQueue(tracks: List<ListenTogetherTrack>, index: Int): LanQueueState {
            val entries = tracks.mapIndexed { offset, track -> LanQueueEntry(offset.toString(36), track) }
            return LanQueueState(entries = entries, currentId = entries[index].id)
        }
    }
}
