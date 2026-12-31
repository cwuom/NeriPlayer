package moe.ouom.neriplayer.core.player.playback.start

import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeatPort
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistencePort
import moe.ouom.neriplayer.core.player.playback.PlaybackQueueNavigation
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatBatchSelection
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackSelector
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

/** 心动模式开着时换歌单（#1081）：新歌单要从头到尾按自己的顺序播，不能只播第一首就转去别的歌 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistSwitchHeartbeatTest {

    @Test
    fun `switching to another playlist plays that playlist instead of recommendations`() = runTest {
        val fixture = Fixture(this)
        fixture.startHeartbeatOn(fixture.original)
        assertEquals(listOf(1L, 101L, 102L, 2L, 3L), fixture.queueIds())

        assertTrue(fixture.commands.playPlaylistImpl(fixture.other, 0))
        runCurrent()

        assertEquals(listOf(11L, 12L, 13L), fixture.queueIds())
        assertEquals(HeartbeatMode.OFF, fixture.heartbeat.heartbeatMode)
        assertEquals(HeartbeatMode.OFF, fixture.heartbeat.heartbeatModeFlow.value)
        assertTrue(fixture.heartbeat.heartbeatInsertedKeysSnapshot().isEmpty())
    }

    @Test
    fun `recommendations requested for the old playlist never reach the new one`() = runTest {
        val fixture = Fixture(this)
        val pending = CompletableDeferred<Unit>()
        fixture.selectionGate = pending
        fixture.startHeartbeatOn(fixture.original)
        assertEquals(listOf(1L, 2L, 3L), fixture.queueIds())

        fixture.commands.playPlaylistImpl(fixture.other, 0)
        pending.complete(Unit)
        runCurrent()

        assertEquals(listOf(11L, 12L, 13L), fixture.queueIds())
        assertEquals(1, fixture.selections)
    }

    @Test
    fun `picking another song from the same playlist keeps heartbeat mode`() = runTest {
        val fixture = Fixture(this)
        fixture.startHeartbeatOn(fixture.original)

        fixture.commands.playPlaylistImpl(fixture.original, 1)
        runCurrent()

        assertEquals(HeartbeatMode.ON, fixture.heartbeat.heartbeatMode)
        assertEquals(listOf(1L, 2L, 101L, 102L, 3L), fixture.queueIds())
    }

    @Test
    fun `a rejected play request leaves the queue and heartbeat mode alone`() = runTest {
        val fixture = Fixture(this)
        fixture.startHeartbeatOn(fixture.original)
        fixture.blocked = true

        assertFalse(fixture.commands.playPlaylistImpl(fixture.other, 0))
        runCurrent()

        assertEquals(HeartbeatMode.ON, fixture.heartbeat.heartbeatMode)
        assertEquals(listOf(1L, 101L, 102L, 2L, 3L), fixture.queueIds())
    }

    @Test
    fun `whoever starts a playlist hears about it only once it really starts`() = runTest {
        val fixture = Fixture(this)
        var starts = 0
        val queueWhenStarted = mutableListOf<List<Long>>()
        fun start() = fixture.commands.playPlaylistImpl(
            fixture.other, 0,
            onStarting = { starts++; assertEquals(starts - 1, queueWhenStarted.size) },
            onStarted = { queueWhenStarted += fixture.queueIds() }
        )
        fixture.blocked = true
        assertFalse(start())
        fixture.blocked = false
        fixture.asksAboutVolume = true
        assertFalse(start())
        assertEquals("the user has not said yes", 0 to 0, starts to queueWhenStarted.size)

        fixture.confirmed()
        assertEquals(1, starts)
        assertEquals(listOf(11L, 12L, 13L), fixture.queueIds())
        fixture.asksAboutVolume = false
        assertTrue(start())
        assertEquals(2, starts)
        assertEquals("the songs are in the queue by then", List(2) { listOf(11L, 12L, 13L) }, queueWhenStarted)
    }

    @Test
    fun `a page far from the player hears about its own request only`() = runTest {
        val fixture = Fixture(this)
        var starts = 0
        fun tap() = PlaybackStartWatch.during({ starts++ }) { fixture.commands.playPlaylistImpl(fixture.other, 0) }
        fixture.blocked = true
        tap()
        PlaybackStartWatch.during({ starts++ }) { }
        fixture.blocked = false
        assertTrue(fixture.commands.playPlaylistImpl(fixture.original, 0))
        assertEquals("the room said no, and somebody else started the next list", 0, starts)

        fixture.asksAboutVolume = true
        tap()
        assertEquals("the user has not said yes", 0, starts)
        fixture.confirmed()
        assertEquals(1, starts)

        fixture.asksAboutVolume = false
        tap()
        assertEquals(2, starts)
    }

    @Test
    fun `skips at the start of a list belong to that request only`() = runTest {
        val fixture = Fixture(this)
        val rule = dislikedSong(fixture.other[0], count = 3)
        val list = DislikesFixture(rule)
        list.installedDuring {
            fixture.asksAboutVolume = true
            assertFalse(fixture.commands.playPlaylistImpl(fixture.other, playAllStartIndex(fixture.other, shuffled = false)))
            fixture.asksAboutVolume = false
            assertTrue(fixture.commands.playPlaylistImpl(fixture.other, 1))
            list.settle()
            assertTrue("the user said no and then tapped that song", list.rejected.isEmpty())

            fixture.asksAboutVolume = true
            assertFalse(fixture.commands.playPlaylistImpl(fixture.other, playAllStartIndex(fixture.other, shuffled = false)))
            fixture.confirmed()
            list.settle()
            assertEquals("this time the user said yes", listOf(setOf(rule.revision)), list.rejected)
        }
    }

    @Test
    fun `a queue continued from another device keeps its order and position even in shuffle mode`() = runTest {
        val fixture = Fixture(this)
        fixture.queue.setShuffleMode(true)

        fixture.commands.playPlaylistImpl(fixture.other, 1, continueFromMs = 42_000L)

        assertEquals(listOf(11L, 12L, 13L), fixture.queueIds())
        assertEquals(1, fixture.queue.snapshot().currentIndex)
        // 参数依次是序号、起始位置，最后一个是能不能改用本机记住的位置
        val start = fixture.starts.single()
        assertEquals(listOf(1, 42_000L, false), listOf(start[0], start[1], start.last()))
    }

    @Test
    fun `songs chosen for an empty queue keep their order in shuffle mode and a long programme goes on where it was`() = runTest {
        val fixture = Fixture(this)
        fixture.queue.setShuffleMode(true)
        fixture.asksAboutVolume = true

        assertFalse(fixture.commands.playPlaylistImpl(fixture.other, 0, keepOrder = true))
        fixture.confirmed()

        assertEquals(listOf(11L, 12L, 13L), fixture.queueIds())
        assertEquals(0, fixture.queue.snapshot().currentIndex)
        assertEquals("the remembered position may be used", true, fixture.starts.single().last())
    }

    private class Fixture(private val scope: TestScope) {
        val starts = mutableListOf<List<Any?>>()
        val original = listOf(song(1L), song(2L), song(3L))
        val other = listOf(song(11L), song(12L), song(13L))
        private val recommendations = listOf(song(101L), song(102L))

        var blocked = false
        var asksAboutVolume = false
        var confirmed: () -> Unit = {}
        var selections = 0
        var selectionGate: CompletableDeferred<Unit>? = null

        private val nowPlaying = NowPlayingStateOwner()
        private val playbackStatus = PlaybackStatusOwner()
        private val playbackResume = mock(PlaybackResumeOwner::class.java)
        private val playbackAttempt = mock(PlaybackAttemptOwner::class.java)
        val queue = PlayerQueueStateStore(AppQueueSongIdentity)
        private val queueSessionBindings = PlayerQueueSessionBindings(queue)

        val heartbeat = PlaybackHeartbeat(
            runtimeSession = mock(PlayerRuntimeSession::class.java).also { session ->
                `when`(session.mainScope).thenReturn(scope)
            },
            nowPlaying = nowPlaying,
            queueStore = queue,
            queueEdits = PlayerQueueEditOwner(AppQueueSongIdentity),
            playbackStatus = playbackStatus,
            listenTogetherGate = mock(ListenTogetherPlaybackGate::class.java),
            backgroundIo = { block -> scope.launch(block = block) },
            port = object : PlaybackHeartbeatPort {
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
            },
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
                    selectionGate?.await()
                    return HeartbeatBatchSelection(recommendations)
                }
            })
        }

        val commands = PlaybackStartCommands(
            engine = mock(PlayerEngineHandles::class.java).also { engine ->
                `when`(engine.initialized).thenReturn(true)
            },
            nowPlaying = nowPlaying,
            queueStore = queue,
            playbackStatus = playbackStatus,
            playbackAttempt = playbackAttempt,
            statePersistence = statePersistence(),
            playbackResume = playbackResume,
            playbackProgressOwner = mock(PlaybackProgressOwner::class.java),
            queueSessionBindings = queueSessionBindings,
            heartbeat = heartbeat,
            // 起播时发布当前歌，心动模式由此检查要不要补歌，与 PlayerManager 的接线一致
            songPlaybackStart = mock(SongPlaybackStart::class.java) { call ->
                if (call.method.name == "playAtIndex") {
                    starts += call.arguments.toList()
                    publishCurrentSong(call.getArgument(0))
                }
                RETURNS_DEFAULTS.answer(call)
            },
            queueNavigation = mock(PlaybackQueueNavigation::class.java),
            eventChannels = PlayerEventChannels(),
            lifecycle = mock(PlaybackLifecyclePort::class.java),
            commandGuard = object : PlaybackCommandGuardPort {
                override fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource) = blocked

                override fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource) = false

                override fun requestUsbExclusiveLoudPlaybackConfirmation(
                    commandSource: PlaybackCommandSource,
                    bypassWarning: Boolean,
                    continuePlayback: () -> Unit,
                ) = (asksAboutVolume && !bypassWarning).also { if (it) confirmed = continuePlayback }
            },
        )

        fun startHeartbeatOn(songs: List<SongItem>) {
            commands.playPlaylistImpl(songs, 0)
            heartbeat.setHeartbeatMode(HeartbeatMode.ON)
            scope.runCurrent()
        }

        fun queueIds(): List<Long> = queue.snapshot().playlist.map { it.id }

        /** 落盘命令的默认参数会直接读播放进度和队列，这几样必须是真的；真正的写盘在这里关掉 */
        private fun statePersistence() = PlayerStatePersistence(
            engine = mock(PlayerEngineHandles::class.java),
            runtimeSession = mock(PlayerRuntimeSession::class.java),
            nowPlaying = nowPlaying,
            queueStore = queue,
            queueSessionBindings = queueSessionBindings,
            playbackStatus = playbackStatus,
            playbackResume = playbackResume,
            playbackAttempt = playbackAttempt,
            currentMedia = mock(CurrentPlaybackMediaOwner::class.java),
            playerPreferences = mock(PlayerPreferencesOwner::class.java),
            listenTogetherGate = mock(ListenTogetherPlaybackGate::class.java),
            statePersistClock = mock(PlaybackStatePersistClock::class.java),
            statePersistenceWriter = mock(PlaybackStateWriter::class.java),
            statePersistenceCoordinator = PlaybackStatePersistenceCoordinator(),
            heartbeat = heartbeat,
            listenTogetherStreams = mock(ListenTogetherStreams::class.java),
            downloads = { mock(PlayerDownloadAccess::class.java) },
            gson = Gson(),
            port = mock(PlayerStatePersistencePort::class.java),
        ).apply { replaceScheduleForTest { _, _, _ -> } }

        private fun publishCurrentSong(index: Int) {
            val song = queue.snapshot().playlist[index]
            nowPlaying.publishCurrentSong(song)
            heartbeat.heartbeatOnCurrentSongChanged(song)
        }

        private fun song(id: Long) =
            SongItem(id, "Song $id", "Artist", "", 0L, 0L, null, channelId = "netease")
    }
}
