package moe.ouom.neriplayer.core.player.heartbeat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatBatchSelection
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackSelector
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackHeartbeatTest {

    @Test
    fun `applied batch is reported once and accounting failure does not interrupt insertion`() = runTest {
        val fixture = Fixture(this)
        fixture.failAccounting = true
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        runCurrent()
        assertTrue(fixture.acceptances.isEmpty())

        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        assertEquals(listOf(fixture.seed to listOf(fixture.candidate)), fixture.acceptances)
        assertEquals(listOf(fixture.seed, fixture.candidate), fixture.queue.snapshot().playlist)
    }

    @Test
    fun `applied empty batch is reported once`() = runTest {
        val fixture = Fixture(this)
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        fixture.selected.complete(emptyList())
        runCurrent()

        assertEquals(listOf(fixture.seed to emptyList<SongItem>()), fixture.acceptances)
        assertEquals(listOf(fixture.seed), fixture.queue.snapshot().playlist)
    }

    @Test
    fun `manually queued duplicate is not reported as an inserted recommendation`() = runTest {
        val fixture = Fixture(this)
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        runCurrent()
        fixture.queue.publish(listOf(fixture.seed, fixture.candidate), 0)

        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        assertEquals(listOf(fixture.seed to emptyList<SongItem>()), fixture.acceptances)
        assertEquals(listOf(fixture.seed, fixture.candidate), fixture.queue.snapshot().playlist)
        assertTrue(fixture.owner.heartbeatInsertedKeysSnapshot().isEmpty())
    }

    @Test
    fun `blocked refill for rebuilt player runs when the old scope is cancelled`() = runTest {
        val fixture = Fixture(this)
        val oldMain = Job()
        fixture.mainScope = CoroutineScope(coroutineContext + oldMain)
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        runCurrent()

        oldMain.cancel()
        fixture.mainScope = this
        fixture.nowPlaying.publishCurrentSong(fixture.candidate)
        fixture.queue.publish(listOf(fixture.candidate), 0)
        fixture.owner.heartbeatOnCurrentSongChanged(fixture.candidate)
        runCurrent()
        assertEquals(1, fixture.selections)

        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        assertEquals(2, fixture.selections)
        assertEquals(listOf(fixture.candidate to emptyList<SongItem>()), fixture.acceptances)
    }

    @Test
    fun `only official empties can mark the runtime candidate list exhausted`() = runTest {
        val fixture = Fixture(this)
        fixture.filteredByDislikes = true
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        fixture.selected.complete(emptyList())
        runCurrent()
        repeat(2) {
            fixture.owner.fillHeartbeatQueueAsync("filtered")
            runCurrent()
        }
        assertFalse(fixture.owner.heartbeatCandidateExhaustedFlow.value)
        assertEquals(3, fixture.acceptances.size)

        fixture.filteredByDislikes = false
        repeat(3) {
            fixture.owner.fillHeartbeatQueueAsync("noCandidate")
            runCurrent()
        }
        assertTrue(fixture.owner.heartbeatCandidateExhaustedFlow.value)
    }

    @Test
    fun `accounting does not block insertion and next refill cannot replace it while suspended`() = runTest {
        val fixture = Fixture(this)
        val accounting = CompletableDeferred<Unit>()
        fixture.accountingGate = accounting
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        assertEquals(listOf(fixture.seed, fixture.candidate), fixture.queue.snapshot().playlist)
        fixture.owner.fillHeartbeatQueueAsync("duringAccounting")
        runCurrent()
        assertEquals(1, fixture.selections)

        accounting.complete(Unit)
        runCurrent()

        assertEquals(2, fixture.selections)
        assertEquals(listOf(fixture.seed to listOf(fixture.candidate), fixture.seed to emptyList()), fixture.acceptances)
    }

    @Test
    fun `cancelled main scope releases refill slot without confirming the batch`() = runTest {
        val fixture = Fixture(this)
        fixture.mainScope = CoroutineScope(coroutineContext + Job().apply { cancel() })
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()
        assertTrue(fixture.acceptances.isEmpty())

        fixture.mainScope = this
        fixture.owner.fillHeartbeatQueueAsync("newScope")
        runCurrent()

        assertEquals(2, fixture.selections)
        assertEquals(listOf(fixture.seed to emptyList<SongItem>()), fixture.acceptances)
    }

    @Test
    fun `switching tracks during accounting refills from the new anchor after completion`() = runTest {
        val fixture = Fixture(this)
        val accounting = CompletableDeferred<Unit>()
        fixture.accountingGate = accounting
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        fixture.nowPlaying.publishCurrentSong(fixture.candidate)
        fixture.queue.select(1)
        fixture.owner.heartbeatOnCurrentSongChanged(fixture.candidate)
        runCurrent()
        assertEquals(1, fixture.selections)

        accounting.complete(Unit)
        runCurrent()

        assertEquals(listOf(fixture.seed to listOf(fixture.candidate), fixture.candidate to emptyList()), fixture.acceptances)
    }

    @Test
    fun `old session with the same seed is discarded before reporting acceptance`() = runTest {
        val fixture = Fixture(this)
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        runCurrent()
        fixture.owner.setHeartbeatMode(HeartbeatMode.OFF)
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        assertEquals(2, fixture.selections)
        assertEquals(listOf(fixture.seed to emptyList<SongItem>()), fixture.acceptances)
        assertEquals(listOf(fixture.seed), fixture.queue.snapshot().playlist)
    }

    @Test
    fun `moved anchor is discarded before reporting acceptance`() = runTest {
        val fixture = Fixture(this)
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        runCurrent()
        fixture.nowPlaying.publishCurrentSong(fixture.seed.copy(id = 3L, channelId = "bili"))
        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        assertTrue(fixture.acceptances.isEmpty())
        assertEquals(listOf(fixture.seed), fixture.queue.snapshot().playlist)
    }

    @Test
    fun `disliking the songs ahead brings a new batch without waiting for the next song`() = runTest {
        val fixture = Fixture(this)
        val ahead = (31L..35L).map { queuedSong(it, artist = "Ahead") }
        val list = DislikesFixture()
        list.onMoreBlocked = fixture.owner::heartbeatOnMoreBlocked
        list.installedDuring {
            fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
            fixture.selected.complete(ahead)
            runCurrent()
            assertEquals(1, fixture.selections)

            list.entries.value = listOf(dislikedSong(ahead[0]))
            list.settle()
            runCurrent()
            assertEquals("four of them can still play", 1, fixture.selections)

            list.entries.value = listOf(dislikedArtist("ahead"))
            list.settle()
            runCurrent()
            assertEquals("none of them can play", 2, fixture.selections)

            list.entries.value = emptyList()
            list.settle()
            runCurrent()
            assertEquals("nothing more is blocked", 2, fixture.selections)
        }
    }

    @Test
    fun `a list read before the first play after a restart brings no batch`() = runTest {
        val fixture = Fixture(this)
        fixture.owner.restoreHeartbeatModeFromState(HeartbeatMode.ON)
        fixture.owner.heartbeatOnMoreBlocked()
        runCurrent()
        assertEquals(0, fixture.selections)

        fixture.owner.heartbeatOnCurrentSongChanged(fixture.candidate)
        runCurrent()
        assertEquals("playback has started", 1, fixture.selections)
        fixture.selected.complete(emptyList())
        runCurrent()
        fixture.owner.heartbeatOnMoreBlocked()
        runCurrent()
        assertEquals(2, fixture.selections)
    }

    @Test
    fun `room takes ownership before result returns so the batch is never reported`() = runTest {
        val fixture = Fixture(this)
        fixture.owner.setHeartbeatMode(HeartbeatMode.ON)
        runCurrent()
        fixture.roomActive = true
        fixture.selected.complete(listOf(fixture.candidate))
        runCurrent()

        assertTrue(fixture.acceptances.isEmpty())
        assertEquals(listOf(fixture.seed), fixture.queue.snapshot().playlist)
    }

    internal class Fixture(scope: TestScope) {
        val seed = song(1)
        val candidate = song(2)
        val selected = CompletableDeferred<List<SongItem>>()
        val acceptances = mutableListOf<Pair<SongItem, List<SongItem>>>()
        var selections = 0
        var filteredByDislikes = false
        var failAccounting = false
        var accountingGate: CompletableDeferred<Unit>? = null
        var roomActive = false
        var mainScope: CoroutineScope = scope
        val nowPlaying = NowPlayingStateOwner().apply { publishCurrentSong(seed) }
        private val identity = object : QueueSongIdentity {
            override fun stableKey(song: SongItem): String = HeartbeatSongIdentity.identityKey(song)
            override fun sameIdentity(song: SongItem, other: SongItem?): Boolean =
                other != null && stableKey(song) == stableKey(other)
            override fun matchKeys(song: SongItem): Set<String> = setOf(stableKey(song))
        }
        val queue = PlayerQueueStateStore(identity).apply { publish(listOf(seed), 0) }
        private val port = object : PlaybackHeartbeatPort {
            override fun scheduleStatePersist(debounceMs: Long) = Unit

            override fun updateCurrentQueue(
                bumpDisplayRevision: Boolean,
                transform: (PlayerQueueSnapshot) -> PlayerQueueSnapshot?,
            ): PlayerQueueSnapshot? = queue.update(transform)

            override fun emitPlaybackCommand(
                type: String,
                source: PlaybackCommandSource,
                queue: List<SongItem>?,
                currentIndex: Int?,
                positionMs: Long?,
                shouldPlay: Boolean?,
            ) = Unit
        }

        val owner = PlaybackHeartbeat(
            runtimeSession = mock(PlayerRuntimeSession::class.java).also { session ->
                `when`(session.mainScope).thenAnswer { mainScope }
            },
            nowPlaying = nowPlaying,
            queueStore = queue,
            queueEdits = PlayerQueueEditOwner(identity),
            playbackStatus = PlaybackStatusOwner(),
            listenTogetherGate = mock(ListenTogetherPlaybackGate::class.java).also { gate ->
                `when`(gate.isActive()).thenAnswer { roomActive }
            },
            backgroundIo = { block -> scope.launch(block = block) },
            port = port,
        ).apply {
            val repository = mock(NeteasePlaymodeIntelligenceRepository::class.java)
            `when`(repository.isLoggedIn()).thenReturn(true)
            installHeartbeatOfficialRepository(repository)
            installHeartbeatSelector(object : HeartbeatNextTrackSelector {
                override suspend fun selectNext(currentSong: SongItem, currentQueue: List<SongItem>): SongItem? = null

                override suspend fun selectBatch(
                    currentSong: SongItem,
                    currentQueue: List<SongItem>,
                    limit: Int,
                ): HeartbeatBatchSelection {
                    selections++
                    val batch = if (selections == 1) selected.await() else emptyList()
                    return HeartbeatBatchSelection(batch, filteredByDislikes)
                }

                override suspend fun onBatchAccepted(currentSong: SongItem, accepted: List<SongItem>) {
                    acceptances += currentSong to accepted
                    accountingGate?.await()
                    if (failAccounting) error("Cannot record batch outcome")
                }
            })
        }

        private fun song(id: Long): SongItem =
            SongItem(id, "Song $id", "Artist", "", 0L, 0L, null, channelId = "netease")
    }
}
