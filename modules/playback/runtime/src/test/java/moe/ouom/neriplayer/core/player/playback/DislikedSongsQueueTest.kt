package moe.ouom.neriplayer.core.player.playback

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridge
import moe.ouom.neriplayer.core.player.dlna.playback.DlnaPlaybackBridgePort
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.heartbeat.queuedSong
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.persistence.PlaybackStateWriter
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.start.ManagedPlaybackStart
import moe.ouom.neriplayer.core.player.playback.start.PlaybackCommandGuardPort
import moe.ouom.neriplayer.core.player.playback.start.PlaybackLifecyclePort
import moe.ouom.neriplayer.core.player.playback.start.SongPlaybackStart
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.core.player.timer.SleepTimerManager
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** 用真的队列走一遍切歌，看「不喜欢」名单里的歌有没有跳过、次数记没记对 */
class DislikedSongsQueueTest {
    private val songs = (1L..5L).map(::queuedSong)
    private val counted = dislikedSong(songs[1], count = 3)
    private val dislikes = DislikesFixture(counted, dislikedSong(songs[2]))
    private val events = mutableListOf<String>()
    private val nowPlaying = NowPlayingStateOwner()
    private val queue = PlayerQueueStateStore(AppQueueSongIdentity)
    private val sleepTimer = mock(SleepTimerManager::class.java)
    private val player = mock(ExoPlayer::class.java)
    private val engine = mock(PlayerEngineHandles::class.java).also {
        `when`(it.initialized).thenReturn(true)
        `when`(it.player).thenReturn(player)
    }
    private val session = mock(PlayerRuntimeSession::class.java).also {
        `when`(it.sleepTimerManager).thenReturn(sleepTimer)
        `when`(it.playbackTransportOwner).thenReturn(mock(PlaybackTransportOwner::class.java))
    }
    private val progress = mock(PlaybackProgressOwner::class.java).also {
        `when`(it.duration).thenReturn(PlaybackStatusOwner().positionMs)
    }
    private val attempt = PlaybackAttemptOwner(Any()) { 0L }
    private val navigation = PlaybackQueueNavigation(
        engine = engine,
        runtimeSession = session,
        nowPlaying = nowPlaying,
        playbackFade = PlaybackFadePreferencesOwner(),
        queueStore = queue,
        playbackStatus = PlaybackStatusOwner(),
        playbackAttempt = attempt,
        statePersistence = mock(PlayerStatePersistence::class.java),
        playbackProgressOwner = progress,
        listenTogetherGate = mock(ListenTogetherPlaybackGate::class.java),
        heartbeat = mock(PlaybackHeartbeat::class.java),
        managedStart = mock(ManagedPlaybackStart::class.java),
        songPlaybackStart = mock(SongPlaybackStart::class.java) { call ->
            if (call.method.name == "playAtIndex") events += "play ${queue.snapshot().playlist[call.getArgument(0)].id}"
            RETURNS_DEFAULTS.answer(call)
        },
        playbackTransport = mock(PlaybackTransport::class.java) { call ->
            if (call.method.name.startsWith("stopPlaybackPreservingQueue")) events += "stop"
            RETURNS_DEFAULTS.answer(call)
        },
        eventChannels = PlayerEventChannels(),
        statePersistenceWriter = mock(PlaybackStateWriter::class.java),
        lifecycle = mock(PlaybackLifecyclePort::class.java),
        commandGuard = mock(PlaybackCommandGuardPort::class.java),
        songPublication = mock(PlaybackSongPublicationPort::class.java),
        genericUrlPrefetch = mock(GenericUrlPrefetchOwner::class.java)
    )
    private val casting = DlnaPlaybackBridge(
        engine = engine,
        runtimeSession = session,
        nowPlaying = nowPlaying,
        queueStore = queue,
        playbackStatus = PlaybackStatusOwner(),
        playbackResume = mock(PlaybackResumeOwner::class.java),
        playbackAttempt = attempt,
        currentMedia = mock(CurrentPlaybackMediaOwner::class.java),
        playerPreferences = mock(PlayerPreferencesOwner::class.java),
        playbackProgressOwner = progress,
        externalLyricOutput = mock(ExternalLyricOutputOwner::class.java),
        persistence = mock(PlayerStatePersistence::class.java),
        asksBeforePlay = { false },
        port = mock(DlnaPlaybackBridgePort::class.java)
    )

    @Test
    fun `a finished song moves on past the disliked ones and leaves the queue alone`() = playingFrom(0) {
        navigation.handleTrackEnded()

        assertEquals(listOf("play 4"), events)
        assertEquals(songs, queue.snapshot().playlist)
        dislikes.settle()
        assertEquals(listOf(setOf(counted.revision)), dislikes.rejected)
    }

    @Test
    fun `next and previous pass over the same songs but only going forward counts`() = playingFrom(3) {
        navigation.previousImpl()
        navigation.nextImpl()
        assertEquals(listOf("play 1", "play 4"), events)
        dislikes.settle()
        assertEquals(1, dislikes.rejected.size)
    }

    @Test
    fun `playback stops when only disliked songs are left`() = playingFrom(0, songs.take(3)) {
        navigation.handleTrackEnded()
        dislikes.settle()
        assertEquals("the ones at the end were due as well", listOf(setOf(counted.revision)), dislikes.rejected)
        navigation.advanceAfterPlaybackFailure("test")
        assertEquals(listOf("stop", "stop"), events)

        nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_ALL)
        navigation.handleTrackEnded()
        assertEquals("repeat all keeps playing the one that is left", "play 1", events.last())
        navigation.advanceAfterPlaybackFailure("test")
        assertEquals("but not when it cannot be played", "stop", events.last())
    }

    @Test
    fun `the sleep timer counts the last song that may play as the last one`() = playingFrom(0, songs.take(3)) {
        `when`(sleepTimer.shouldStopOnTrackEnd(true)).thenReturn(true)
        `when`(sleepTimer.timerState).thenReturn(MutableStateFlow(SleepTimerState(isActive = true, mode = SleepTimerMode.FINISH_PLAYLIST)))
        navigation.handleTrackEnded()
        assertTrue(events.isEmpty())
        assertEquals(null, casting.peekNextAutoTrack())
        dislikes.settle()
        assertEquals("the one left at the end was due", listOf(setOf(counted.revision)), dislikes.rejected)
    }

    @Test
    fun `going back to a song whose skips are used up says that it is back`() = playingFrom(2) {
        val spent = counted.copy(suppressUsed = 3)
        dislikes.entries.value = listOf(spent)
        dislikes.settle()
        navigation.previousImpl()
        assertEquals(listOf("play 2"), events)
        dislikes.settle()
        assertEquals(listOf(songs[1] to spent), dislikes.notices)
    }

    @Test
    fun `a failing song is followed by one that may play`() = playingFrom(0) {
        navigation.advanceAfterPlaybackFailure("test")
        assertEquals(listOf("play 4"), events)
    }

    @Test
    fun `a new shuffled round does not start with a disliked song`() = playingFrom(4) {
        nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_ALL)
        queue.setShuffleMode(true)
        `when`(player.shuffleModeEnabled).thenReturn(true)
        repeat(30) {
            queue.publish(songs, 4)
            navigation.handleTrackEnded()
        }
        assertEquals(30, events.size)
        assertEquals("the one that just ended does not play again either", emptySet<String>(), events.toSet() - setOf("play 1", "play 4"))
    }

    @Test
    fun `a speaker is given the song that will really play next`() = playingFrom(0) {
        assertEquals(songs[3], casting.peekNextAutoTrack())
        queue.select(4)
        assertEquals(null, casting.peekNextAutoTrack())
        nowPlaying.updateRepeatModeSetting(Player.REPEAT_MODE_ALL)
        assertEquals(songs[0], casting.peekNextAutoTrack())
        dislikes.settle()
        assertTrue("asking is not skipping", dislikes.rejected.isEmpty())
    }

    private fun playingFrom(index: Int, playlist: List<SongItem> = songs, block: () -> Unit) =
        dislikes.installedDuring {
            queue.publish(playlist, index)
            block()
        }
}
