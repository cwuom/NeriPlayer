package moe.ouom.neriplayer.core.player.playback

import android.content.Context
import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.ltw.PlayerManagerListenTogetherHost
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.service.presentation.AndroidPlaybackServicePresentationSource
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.FakeListenTogetherAccess
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.core.player.usb.recovery.UsbExclusiveLivenessOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressUpdatesTest {
    private val manager = PlayerManager
    private val fake = FakeExoPlayer()
    private val previousMain = manager.mainScope
    private val previousSong = manager.currentSongFlow.value
    private val previousQueue = manager.currentQueueSnapshot()
    private val previousLiveness = manager.usbExclusiveLivenessOwner
    private val previousVisible = manager.engine.interactiveNowPlayingVisible
    private val liveness = mock(UsbExclusiveLivenessOwner::class.java)
    private val previousStats = manager.playbackStatsOwner
    private val attempt = manager.playbackAttempt.snapshotForTest()
    private val startup = manager.playbackStartupWatchdog.snapshotForTest()
    private val runtime = manager.playbackRuntimeWatchdog.snapshotForTest()
    private val initialized = manager.initialized
    private val previousPlayer = manager.engine.playerForTest
    private val position = manager.playbackPositionFlow.value
    private val duration = manager.playbackProgressOwner.duration.value
    private val previousSeek = manager.playbackProgressOwner.pendingSeekPositionOrNull()
    private val expedited = manager.playbackProgressOwner.expeditedYouTubeSeekRecoveryPending

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
        manager.updateInteractiveNowPlayingVisible(false)
        manager.playbackAttempt.overrideForTest { copy(pendingMediaLoadActive = false) }
        manager.playbackAttempt.resetProgressBaseline(0L)
        manager.playbackProgressOwner.clearPendingSeekPosition()
        fake.playbackState = Player.STATE_READY
        fake.playWhenReady = true
        fake.isPlaying = true
        fake.positionMs = 2_000L
        fake.durationMs = 180_000L
    }

    @After
    fun tearDown() {
        manager.progressUpdates.stopProgressUpdatesImpl()
        manager.engine.installForTest(player = previousPlayer, initialized = initialized)
        manager.runtimeSession.installForTest(
            mainScope = previousMain,
            playbackStatsOwner = previousStats,
            usbExclusiveLivenessOwner = previousLiveness
        )
        manager.updateInteractiveNowPlayingVisible(previousVisible)
        manager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
        manager.nowPlaying.publishCurrentSong(previousSong)
        manager.playbackAttempt.restoreForTest(attempt)
        manager.playbackStartupWatchdog.restoreForTest(startup)
        manager.playbackRuntimeWatchdog.restoreForTest(runtime)
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, position)
        manager.playbackProgressOwner.setDuration(duration)
        manager.playbackProgressOwner.clearPendingSeekPosition()
        previousSeek?.let(manager.playbackProgressOwner::rememberPendingSeekPosition)
        manager.playbackProgressOwner.setExpeditedYouTubeSeekRecoveryPending(expedited)
        manager.playbackProgressOwner.resetStatsClock()
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `starting updates during teardown never reads a detached player`() {
        manager.engine.installForTest(player = fake.player, initialized = false)
        manager.progressUpdates.startProgressUpdates()
        verify(fake.player, never()).currentMediaItem
        manager.engine.installForTest(player = null, initialized = false)
        manager.progressUpdates.startProgressUpdates()
        assertFalse(manager.playbackProgressTicker.isRunning())
        manager.engine.installForTest(initialized = true)
        manager.progressUpdates.startProgressUpdates()
        assertFalse(manager.playbackProgressTicker.isRunning())
    }

    @Test
    fun `startup and runtime monitoring share a single actual position sample`() = runTest {
        startUpdates()
        assertTrue(manager.playbackAttempt.progressAdvanceReported)
        assertEquals(2_000L, manager.playbackPositionFlow.value)
        assertEquals(2_000L, manager.playbackRuntimeWatchdog.snapshotForTest().lastProgressPositionMs)
        verify(fake.player).currentPosition
    }

    @Test
    fun `the displayed seek target cannot make a stalled player look healthy`() = runTest {
        fake.positionMs = 0L
        manager.playbackProgressOwner.rememberPendingSeekPosition(45_000L)
        startUpdates()
        assertFalse(manager.playbackAttempt.progressAdvanceReported)
        assertEquals(45_000L, manager.playbackPositionFlow.value)
        verify(fake.player).currentPosition
    }

    @Test
    fun `an active ticker stops on detach without reading the released player again`() = runTest {
        manager.playbackAttempt.markProgressAdvanceReported()
        startUpdates()
        assertTrue(manager.playbackProgressTicker.isRunning())
        manager.engine.installForTest(player = null)
        advanceTimeBy(5_000L)
        runCurrent()
        assertFalse(manager.playbackProgressTicker.isRunning())
        verify(fake.player).currentPosition
    }

    @Test
    fun `startup buffering waits for playback events and resumes fast sampling when ready`() = runTest {
        fake.playbackState = Player.STATE_BUFFERING
        fake.isPlaying = false
        fake.positionMs = 0L
        startUpdates()
        advanceTimeBy(1_100L)
        verify(fake.player, times(5)).currentPosition
        fake.isPlaying = true
        fake.playbackState = Player.STATE_READY
        manager.progressUpdates.startProgressUpdates()
        runCurrent()
        verify(fake.player, times(6)).currentPosition
        fake.positionMs = 2_000L
        advanceTimeBy(80L)
        runCurrent()
        assertTrue(manager.playbackAttempt.progressAdvanceReported)
    }

    @Test
    fun `steady background playback samples twenty times a minute and wakes on return`() = runTest {
        startBackgroundSong()
        repeat(19) {
            fake.positionMs += 3_000L
            advanceTimeBy(3_000L)
            runCurrent()
        }
        advanceTimeBy(2_999L)
        verify(fake.player, times(20)).currentPosition

        fake.positionMs += 2_999L
        `when`(liveness.appInForeground).thenReturn(true)
        manager.updateUsbExclusiveForegroundState(true, "test_resume")
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
        fake.positionMs += 1_500L
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
    }

    @Test
    fun `opening now playing interrupts a long wait and keeps interactive cadence`() = runTest {
        startBackgroundSong()
        fake.positionMs += 100L
        advanceTimeBy(100L)
        manager.updateInteractiveNowPlayingVisible(true)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
        fake.positionMs += 250L
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
    }

    @Test
    fun `an unresolved seek and an approaching track end keep the normal background interval`() = runTest {
        manager.playbackProgressOwner.rememberPendingSeekPosition(70_000L)
        startBackgroundSong()
        fake.positionMs = fake.durationMs - 4_000L
        manager.playbackProgressOwner.clearPendingSeekPosition()
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
        fake.positionMs += 1_500L
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
    }

    @Test
    fun `Bilibili segments and shared listening retain regular background samples`() = runTest {
        val access = FakeListenTogetherAccess()
        PlayerTestEnvironment.install(access)
        access.sessionState.value = access.sessionState.value.copy(roomId = "room")
        startBackgroundSong()
        access.sessionState.value = access.sessionState.value.copy(roomId = null)
        val biliSong = checkNotNull(manager.currentSongFlow.value).copy(album = SongSourceTags.BILIBILI)
        manager.nowPlaying.publishCurrentSong(biliSong)
        fake.positionMs += 1_500L
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
        fake.positionMs += 1_500L
        advanceTimeBy(1_500L)
        runCurrent()
        assertEquals(fake.positionMs, manager.playbackPositionFlow.value)
    }

    /** 换歌时地址还没找到，播放器仍报着上一首的 45 秒。存档、通知栏和房间各读各的，看到的都只能是新歌的起点 */
    @Test
    fun `a state saved while the address is looked up keeps the start of the new song`() = runTest {
        lookUpAddress()
        assertEquals(NEW_START_MS, manager.statePersistence.prepareStatePersist()?.snapshotForTest?.playback?.positionMs)
    }

    @Test
    fun `the media session shows the start of the new song while its address is looked up`() = runTest {
        lookUpAddress()
        assertEquals(NEW_START_MS, AndroidPlaybackServicePresentationSource(mock(Context::class.java)).playback().playerPositionMs)
    }

    @Test
    fun `a room is told the start of the new song while its address is looked up`() = runTest {
        lookUpAddress()
        assertEquals(NEW_START_MS, PlayerManagerListenTogetherHost.playbackPositionMs())
    }

    private fun TestScope.lookUpAddress() {
        val song = SongItem(8L, "next", "artist", "album", 1L, fake.durationMs, null, channelId = "netease")
        manager.publishCurrentQueue(listOf(song), 0)
        manager.nowPlaying.publishCurrentSong(song)
        manager.playbackAttempt.beginMediaLoad(NEW_START_MS)
        manager.playbackStatus.publishPosition(PlaybackStatusWriter.PLAYBACK_CONTROL, NEW_START_MS)
        fake.positionMs = 45_000L
        startUpdates()
        advanceTimeBy(3_000L)
        runCurrent()
    }

    private fun TestScope.startBackgroundSong() {
        manager.runtimeSession.installForTest(usbExclusiveLivenessOwner = liveness)
        manager.nowPlaying.publishCurrentSong(SongItem(7L, "track", "artist", "album", 1L, fake.durationMs, null))
        manager.playbackAttempt.markProgressAdvanceReported()
        fake.positionMs = 30_000L
        startUpdates()
    }

    private fun TestScope.startUpdates() {
        manager.runtimeSession.installForTest(mainScope = backgroundScope, playbackStatsOwner = mock(PlaybackStatsOwner::class.java))
        manager.engine.installForTest(player = fake.player, initialized = true)
        manager.progressUpdates.startProgressUpdates()
        runCurrent()
    }

    private companion object {
        const val NEW_START_MS = 12_000L
    }
}
