package moe.ouom.neriplayer.core.player

import android.app.Application
import android.content.Context
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.player.runtime.stats.PENDING_TRACK_END_DEDUPLICATION_KEY
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.route.PlayerManagerUsbPlaybackRoutePort
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController

class PlayerManagerPlaybackIntentTest {
    private val previousUsbExclusive = PlayerManager.usbExclusivePlaybackEnabled
    private val previousResumeRequested = PlayerManager.resumePlaybackRequested
    private val previousPlayWhenReady = PlayerManager.playWhenReadyFlow.value
    private val previousControlPlaying = PlayerManager.playbackControlPlayingFlow.value
    private val previousAttempt = PlayerManager.playbackAttempt.snapshotForTest()
    private val previousSong = PlayerManager.currentSongFlow.value
    private val previousQueue = PlayerManager.currentQueueSnapshot()
    private val previousQueueRevision = PlayerManager.currentQueueDisplayRevisionFlow.value
    private val activeJob = Job()

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
    }

    @After
    fun tearDown() {
        activeJob.cancel()
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = previousUsbExclusive) }
        PlayerManager.playbackResume.updateResumeRequested(previousResumeRequested)
        PlayerManager.nowPlaying.publishPlayWhenReady(previousPlayWhenReady)
        PlayerManager.nowPlaying.publishPlaybackControlPlaying(previousControlPlaying)
        PlayerManager.nowPlaying.publishCurrentSong(previousSong)
        PlayerManager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
        PlayerManager.nowPlaying.restoreQueueDisplayRevisionForTest(previousQueueRevision)
        PlayerManager.playbackAttempt.overrideForTest {
            copy(
                playJob = previousAttempt.playJob,
                lastHandledTrackEndKey = previousAttempt.lastHandledTrackEndKey,
                lastTrackEndHandledAtMs = previousAttempt.lastTrackEndHandledAtMs
            )
        }
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `ordinary playback does not read system volume for an inactive USB path`() {
        val context = mock(Application::class.java)
        val previous = PlayerManager.engine.applicationForTest
        val previousConfirmation = PlayerManager.usbExclusiveLoudPlaybackConfirmationFlow.value
        try {
            PlayerManager.engine.installForTest(application = context)
            fun request(enabled: Boolean): Boolean {
                PlayerManager.playerPreferences.updateOutput { it.copy(usbExclusivePlaybackEnabled = enabled) }
                return PlayerManager.requestUsbExclusiveLoudPlaybackConfirmation(
                    PlaybackCommandSource.LOCAL, continuePlayback = { error("unexpected playback") }
                )
            }
            assertNull(previousConfirmation)
            assertFalse(request(false))
            verify(context, never()).getSystemService(Context.AUDIO_SERVICE)
            request(true)
            verify(context).getSystemService(Context.AUDIO_SERVICE)
        } finally {
            PlayerManager.usbExclusiveLoudPlaybackConfirmationFlow.value
                ?.takeIf { it !== previousConfirmation }?.let { PlayerManager.cancelUsbExclusiveLoudPlayback(it.id) }
            PlayerManager.engine.installForTest(application = previous)
        }
    }

    @Test
    fun `usb exclusive transport starts from the sink only while playback is wanted`() {
        PlayerManager.playbackResume.updateResumeRequested(false)
        PlayerManager.nowPlaying.publishPlayWhenReady(true)
        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = false) }
        assertFalse(PlayerManager.shouldStartUsbExclusiveTransportFromSink())

        PlayerManager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        PlayerManager.nowPlaying.publishPlayWhenReady(false)
        PlayerManager.nowPlaying.publishPlaybackControlPlaying(false)
        assertFalse(PlayerManager.shouldStartUsbExclusiveTransportFromSink())

        PlayerManager.nowPlaying.publishPlaybackControlPlaying(true)
        assertTrue(PlayerManager.shouldStartUsbExclusiveTransportFromSink())

        PlayerManager.nowPlaying.publishPlaybackControlPlaying(false)
        PlayerManager.nowPlaying.publishPlayWhenReady(true)
        assertTrue(PlayerManager.shouldStartUsbExclusiveTransportFromSink())

        PlayerManager.nowPlaying.publishPlayWhenReady(false)
        PlayerManager.playbackResume.updateResumeRequested(true)
        PlayerManager.nowPlaying.publishPlaybackControlPlaying(false)
        assertTrue(PlayerManager.shouldStartUsbExclusiveTransportFromSink())
    }

    @Test
    fun `an exclusive output that fails while the address is looked up keeps the start of the song`() {
        val manager = PlayerManager
        val fake = FakeExoPlayer().apply { mediaItem = null }
        val previousPosition = manager.playbackPositionFlow.value
        manager.publishCurrentQueue(listOf(song(1L)), 0)
        manager.nowPlaying.publishCurrentSong(song(1L))
        manager.playerPreferences.updateOutput { current -> current.copy(usbExclusivePlaybackEnabled = true) }
        manager.playbackResume.updateResumeRequested(true)
        manager.playbackAttempt.beginMediaLoad(42_000L)
        manager.statePersistenceCoordinator.close()
        try {
            fake.installInto(manager) { PlayerManagerUsbPlaybackRoutePort.stopAfterNativeFailure("player_pcm_write_stalled") }

            assertEquals(42_000L, manager.playbackPositionFlow.value)
            assertEquals(42_000L, manager.usbExclusiveInterruptedPlaybackIntent?.positionMs)
        } finally {
            UsbExclusiveSessionController.clearRecoverablePlayerPcmOpenBlock("test")
            UsbExclusiveAudioPathTracker.clearForcedSystemFallback()
            manager.usbInterruptedPlaybackOwner.clear("test")
            manager.playbackAttempt.restoreForTest(previousAttempt)
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
            manager.statePersistenceCoordinator.reopen()
        }
        assertNull("the next test must be able to open the output", UsbExclusiveSessionController.playerPcmOpenGateReason())
    }

    @Test
    fun `playback snapshot resumes while a resume request or play job is pending`() {
        PlayerManager.playbackResume.updateResumeRequested(false)
        PlayerManager.playbackAttempt.overrideForTest { copy(playJob = null) }
        assertFalse(PlayerManager.statePersistence.shouldResumePlaybackSnapshot())

        PlayerManager.playbackAttempt.overrideForTest { copy(playJob = Job().apply { complete() }) }
        assertFalse(PlayerManager.statePersistence.shouldResumePlaybackSnapshot())

        PlayerManager.playbackAttempt.overrideForTest { copy(playJob = activeJob) }
        assertTrue(PlayerManager.statePersistence.shouldResumePlaybackSnapshot())

        PlayerManager.playbackAttempt.overrideForTest { copy(playJob = null) }
        PlayerManager.playbackResume.updateResumeRequested(true)
        assertTrue(PlayerManager.statePersistence.shouldResumePlaybackSnapshot())
    }

    @Test
    fun `queue updates publish the transformed snapshot and bump the display revision on request`() {
        val first = song(1L)
        val second = song(2L)
        PlayerManager.publishCurrentQueue(listOf(first, second), 0)
        val revision = PlayerManager.currentQueueDisplayRevisionFlow.value

        val selected = PlayerManager.updateCurrentQueue { it.selecting(1) }
        assertEquals(1, selected?.currentIndex)
        assertSame(second, PlayerManager.currentPlaylist[PlayerManager.currentIndex])
        assertEquals(revision, PlayerManager.currentQueueDisplayRevisionFlow.value)

        PlayerManager.updateCurrentQueue(bumpDisplayRevision = true) { it.selecting(0) }
        assertEquals(0, PlayerManager.currentIndex)
        assertEquals(revision + 1, PlayerManager.currentQueueDisplayRevisionFlow.value)

        assertNull(PlayerManager.updateCurrentQueue(bumpDisplayRevision = true) { null })
        assertEquals(0, PlayerManager.currentIndex)
        assertEquals(revision + 1, PlayerManager.currentQueueDisplayRevisionFlow.value)
    }

    @Test
    fun `track end fallback records the current song key for deduplication`() {
        PlayerManager.playbackAttempt.markTrackEndHandledForStatsFallback(mediaId = null, fallbackSongKey = null)
        assertEquals(PENDING_TRACK_END_DEDUPLICATION_KEY, PlayerManager.playbackAttempt.lastHandledTrackEndKey)

        val current = song(3L)
        PlayerManager.playbackAttempt.markTrackEndHandledForStatsFallback(
            mediaId = null,
            fallbackSongKey = current.stableKey()
        )
        assertEquals(current.stableKey(), PlayerManager.playbackAttempt.lastHandledTrackEndKey)
    }

    @Test
    fun `current song identity ignores display-only edits`() {
        val current = song(4L)
        PlayerManager.nowPlaying.publishCurrentSong(null)
        assertFalse(PlayerManager.isCurrentSong(current))

        PlayerManager.nowPlaying.publishCurrentSong(current)
        assertTrue(PlayerManager.isCurrentSong(current.copy(customName = "Renamed")))
        assertFalse(PlayerManager.isCurrentSong(song(5L)))
    }

    @Test
    fun `player actions are dropped until the player exists`() {
        assertFalse(PlayerManager.isPlayerInitialized())
        var ran = false

        PlayerManager.runPlayerActionOnMainThread { ran = true }

        assertFalse(ran)
    }

    @Test
    fun `local song switches are not blocked outside a listen together room`() {
        val song = song(6L)

        assertFalse(PlayerManager.shouldBlockLocalSongSwitch(song, PlaybackCommandSource.REMOTE_SYNC))
        assertFalse(PlayerManager.shouldBlockLocalSongSwitch(song, PlaybackCommandSource.LOCAL))
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null
    )
}
