package moe.ouom.neriplayer.core.player.playback.volume

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackVolumeOwnerTest {
    private val testScope = TestScope(StandardTestDispatcher())
    private val port = FakePlaybackVolumePort(testScope)
    private val owner = PlaybackVolumeOwner(port).also { port.owner = it }

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher(testScope.testScheduler))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `fade in ramps to full volume and forgets its job when done`() = testScope.runTest {
        port.playerVolume = 0f
        port.playerStarted.value = true

        owner.startFadeIn(fadeDurationMs = 200L)
        assertTrue(owner.volumeFadeJobForTest?.isActive == true)
        advanceUntilIdle()

        assertEquals(1f, port.playerVolume, 0f)
        assertNull(owner.volumeFadeJobForTest)
    }

    @Test
    fun `fade in holds the start volume until the player actually plays`() = testScope.runTest {
        port.playerVolume = 0f

        owner.startFadeIn(fadeDurationMs = 500L)
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(0f, port.playerVolume, 0f)
        assertTrue(owner.volumeFadeJobForTest?.isActive == true)
        port.playerStarted.value = true
        runCurrent()
        assertEquals(0f, port.playerVolume, 0f)
        advanceTimeBy(250L)
        runCurrent()
        assertTrue("volume=${port.playerVolume}", port.playerVolume > 0f && port.playerVolume < 1f)
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(1f, port.playerVolume, 0f)
        assertNull(owner.volumeFadeJobForTest)
    }

    @Test
    fun `cancelling a fade before playback starts never ramps the volume`() = testScope.runTest {
        port.playerVolume = 0f
        owner.startFadeIn(fadeDurationMs = 500L)
        advanceTimeBy(100L)
        runCurrent()
        val writes = port.volumeWrites

        owner.cancelVolumeFade()
        port.playerStarted.value = true
        advanceUntilIdle()

        assertEquals(writes, port.volumeWrites)
        assertEquals(0f, port.playerVolume, 0f)
    }

    @Test
    fun `a rebuffer during the ramp does not restart the fade`() = testScope.runTest {
        port.playerVolume = 0f
        port.playerStarted.value = true
        val volumes = mutableListOf<Float>()
        port.onVolumeWrite = { volumes += it }

        owner.startFadeIn(fadeDurationMs = 500L)
        advanceTimeBy(250L)
        runCurrent()
        port.playerStarted.value = false
        advanceTimeBy(100L)
        port.playerStarted.value = true
        advanceUntilIdle()

        assertEquals(volumes.sorted(), volumes)
        assertEquals(1f, volumes.last(), 0f)
        assertNull(owner.volumeFadeJobForTest)
    }

    @Test
    fun `fade in is skipped while the route mute holds a restore volume`() = testScope.runTest {
        owner.overrideAudioRouteMuteForTest(restoreVolume = 0.7f, suppressed = true)
        port.playerVolume = 0f

        owner.startFadeIn(fadeDurationMs = 200L)
        advanceUntilIdle()

        assertNull(owner.volumeFadeJobForTest)
        assertEquals(0f, port.playerVolume, 0f)
        assertEquals(0f, owner.volumeWhileAudioRouteMuted(0.5f), 0f)
    }

    @Test
    fun `cancelling a fade only resets the volume when asked and not muted`() {
        val fade = Job()
        owner.volumeFadeJobForTest = fade
        port.playerVolume = 0.3f

        owner.cancelVolumeFade()

        assertTrue(fade.isCancelled)
        assertNull(owner.volumeFadeJobForTest)
        assertEquals(0.3f, port.playerVolume, 0f)

        owner.cancelVolumeFade(resetToFull = true)
        assertEquals(1f, port.playerVolume, 0f)

        port.playerVolume = 0f
        owner.overrideAudioRouteMuteForTest(restoreVolume = 0.5f)
        owner.cancelVolumeFade(resetToFull = true)
        assertEquals(0f, port.playerVolume, 0f)
    }

    @Test
    fun `a scheduled pause is tracked until it runs and keeps playback controls in sync`() = testScope.runTest {
        val release = CompletableDeferred<Unit>()

        owner.schedulePauseAfterFadeOut { release.await() }

        assertTrue(owner.isPendingPauseActive())
        assertEquals(listOf(true), port.syncedPendingPauseStates)
        release.complete(Unit)
        advanceUntilIdle()

        assertFalse(owner.isPendingPauseActive())
        assertNull(owner.pendingPauseJobForTest)
        assertEquals(listOf(true, false), port.syncedPendingPauseStates)
    }

    @Test
    fun `a replaced pause does not clear the newer pending pause`() = testScope.runTest {
        owner.schedulePauseAfterFadeOut { }
        val first = owner.pendingPauseJobForTest
        owner.schedulePauseAfterFadeOut { CompletableDeferred<Unit>().await() }
        val second = owner.pendingPauseJobForTest

        runCurrent()

        assertTrue("first=$first", first?.isCompleted == true)
        assertTrue(owner.pendingPauseJobForTest === second)
        assertTrue(owner.isPendingPauseActive())
        owner.cancelPendingPauseRequest()
    }

    @Test
    fun `detaching a running pause keeps the job alive`() = testScope.runTest {
        owner.schedulePauseAfterFadeOut { CompletableDeferred<Unit>().await() }
        val job = owner.pendingPauseJobForTest

        owner.detachPendingPause()

        assertNull(owner.pendingPauseJobForTest)
        assertTrue(job?.isActive == true)
        assertEquals(listOf(true, false), port.syncedPendingPauseStates)
        job?.cancel()
    }

    @Test
    fun `cancelling a pending pause restores full volume only when one was pending`() = testScope.runTest {
        port.playerVolume = 0.2f
        owner.cancelPendingPauseRequest(resetVolumeToFull = true)
        assertEquals(0.2f, port.playerVolume, 0f)

        owner.schedulePauseAfterFadeOut { CompletableDeferred<Unit>().await() }
        val job = owner.pendingPauseJobForTest
        owner.cancelPendingPauseRequest(resetVolumeToFull = true)

        assertTrue(job?.isCancelled == true)
        assertFalse(owner.isPendingPauseActive())
        assertEquals(1f, port.playerVolume, 0f)
    }

    @Test
    fun `route loss mutes once and keeps the first audible restore volume`() {
        port.playerVolume = 0.8f
        owner.suppressPlaybackForAudioRouteLoss("unplugged")
        port.playerVolume = 0.3f
        owner.suppressPlaybackForAudioRouteLoss("unplugged_again")

        assertEquals(0f, port.playerVolume, 0f)
        assertEquals(0.8f, owner.audioRouteMuteRestoreVolume)
        assertTrue(owner.audioRouteMuteSuppressedFlow.value)
        assertTrue(owner.isAudioRouteMuteSuppressed())
        assertEquals(listOf("audio_route_mute_entered", "audio_route_mute_entered"), port.watchdogResets)

        owner.restoreAudioRouteMute()

        assertEquals(0.8f, port.playerVolume, 0f)
        assertNull(owner.audioRouteMuteRestoreVolume)
        assertFalse(owner.audioRouteMuteSuppressedFlow.value)
        assertEquals(listOf("audio_route_mute_restored"), port.watchdogSchedules)
    }

    @Test
    fun `route loss on a silent player or while casting does not mute`() {
        port.playerVolume = 0f
        owner.suppressPlaybackForAudioRouteLoss("silent")
        assertFalse(owner.audioRouteMuteSuppressedFlow.value)
        assertEquals(listOf("audio_route_mute_noop"), port.watchdogResets)

        port.playerVolume = 0.6f
        port.casting = true
        owner.suppressPlaybackForAudioRouteLoss("casting")
        assertNull(owner.audioRouteMuteRestoreVolume)
        assertEquals(0.6f, port.playerVolume, 0f)
    }

    @Test
    fun `route loss during a fade or media load restores to full volume`() {
        port.playerVolume = 0.05f
        port.pendingMediaLoad = true

        owner.suppressPlaybackForAudioRouteLoss("loading")

        assertEquals(1f, owner.audioRouteMuteRestoreVolume)
    }

    @Test
    fun `listener mute waits for an explicit restore`() {
        port.listenTogetherListener = true
        port.playbackActive = true
        port.playerVolume = 0.5f
        owner.suppressPlaybackForAudioRouteLoss("listener")

        owner.restorePlaybackAfterTransientAudioRouteLoss("route_back")
        owner.clearAudioRouteMuteSuppression("route_restored")

        assertTrue(owner.audioRouteMuteRequiresExplicitRestore)
        assertTrue(owner.audioRouteMuteSuppressedFlow.value)
        assertEquals(0f, port.playerVolume, 0f)

        owner.clearAudioRouteMuteSuppression("released", preserveExplicitRestore = false)

        assertNull(owner.audioRouteMuteRestoreVolume)
        assertFalse(owner.audioRouteMuteRequiresExplicitRestore)
        assertFalse(owner.audioRouteMuteSuppressedFlow.value)
        assertEquals("audio_route_mute_cleared", port.watchdogResets.last())
    }

    @Test
    fun `transient route recovery restores volume only for active playback`() {
        owner.overrideAudioRouteMuteForTest(restoreVolume = 0.6f, suppressed = true)
        port.playerVolume = 0f

        owner.restorePlaybackAfterTransientAudioRouteLoss("idle")

        assertEquals(0f, port.playerVolume, 0f)
        assertFalse(owner.audioRouteMuteSuppressedFlow.value)

        owner.overrideAudioRouteMuteForTest(restoreVolume = 0.6f, suppressed = true)
        port.playbackActive = true
        owner.restorePlaybackAfterTransientAudioRouteLoss("playing")

        assertEquals(0.6f, port.playerVolume, 0f)
        assertEquals(listOf("audio_route_mute_transient_restored"), port.watchdogSchedules)
    }

    @Test
    fun `restoring without a captured volume only clears the flags`() {
        owner.overrideAudioRouteMuteForTest(requiresExplicitRestore = true, suppressed = true)
        port.playerVolume = 0.4f

        owner.restoreAudioRouteMute()

        assertEquals(0.4f, port.playerVolume, 0f)
        assertFalse(owner.audioRouteMuteRequiresExplicitRestore)
        assertFalse(owner.audioRouteMuteSuppressedFlow.value)
        assertTrue(port.watchdogResets.isEmpty())
    }

    @Test
    fun `fade out steps down to silence while playing`() = testScope.runTest {
        port.playing = true
        port.playerVolume = 0.8f

        owner.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 200L)

        assertEquals(0f, port.playerVolume, 0f)
    }

    @Test
    fun `fade out is skipped when disabled or not playing`() = testScope.runTest {
        port.playerVolume = 0.8f
        owner.fadeOutCurrentPlaybackIfNeeded(enabled = false, fadeOutDurationMs = 200L)
        owner.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 200L)

        assertEquals(0.8f, port.playerVolume, 0f)
    }

    @Test
    fun `fade out keeps a muted route silent`() = testScope.runTest {
        port.playing = true
        port.playerVolume = 0.8f
        val fade = launch { owner.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 200L) }
        runCurrent()

        owner.suppressPlaybackForAudioRouteLoss("fade_out")
        // 未静音时第二步会把音量降到 0.48
        advanceTimeBy(50L)
        runCurrent()

        assertTrue(owner.audioRouteMuteSuppressedFlow.value)
        assertEquals(0f, port.playerVolume, 0f)
        advanceUntilIdle()
        assertTrue(fade.isCompleted)
    }

    @Test
    fun `pause volume is restored only when the route is not muted`() {
        port.playerVolume = 0f
        owner.restoreFullVolumeUnlessMuted()
        assertEquals(1f, port.playerVolume, 0f)

        port.playerVolume = 0f
        owner.overrideAudioRouteMuteForTest(restoreVolume = 0.5f)
        owner.restoreFullVolumeUnlessMuted()
        assertEquals(0f, port.playerVolume, 0f)
    }

    @Test
    fun `uninitialized player is never touched`() {
        port.playerInitialized = false
        owner.volumeFadeJobForTest = Job()

        owner.cancelVolumeFade(resetToFull = true)
        owner.suppressPlaybackForAudioRouteLoss("no_player")

        assertEquals(0, port.volumeWrites)
        assertNull(owner.audioRouteMuteRestoreVolume)
    }

    @Test
    fun `cancelling a finished fade only drops the stale job`() {
        owner.volumeFadeJobForTest = Job().apply { complete() }
        port.playerVolume = 0.3f
        val writes = port.volumeWrites

        owner.cancelVolumeFade()

        assertNull(owner.volumeFadeJobForTest)
        assertEquals(writes, port.volumeWrites)
    }

    @Test
    fun `cancelling without a pending pause or reset leaves the volume alone`() {
        port.playerVolume = 0.2f
        val writes = port.volumeWrites

        owner.cancelPendingPauseRequest()
        owner.pendingPauseJobForTest = Job().apply { complete() }
        owner.cancelPendingPauseRequest(resetVolumeToFull = true)

        assertNull(owner.pendingPauseJobForTest)
        assertEquals(writes, port.volumeWrites)
        assertEquals(listOf(false, false, false), port.syncedPendingPauseStates)
    }

    @Test
    fun `a cancelled pause keeps a muted route or a released player silent`() = testScope.runTest {
        owner.schedulePauseAfterFadeOut { CompletableDeferred<Unit>().await() }
        owner.overrideAudioRouteMuteForTest(restoreVolume = 0.5f, suppressed = true)
        port.playerVolume = 0f
        owner.cancelPendingPauseRequest(resetVolumeToFull = true)
        assertEquals("muted route", 0f, port.playerVolume, 0f)

        owner.overrideAudioRouteMuteForTest(restoreVolume = null, suppressed = false)
        owner.schedulePauseAfterFadeOut { CompletableDeferred<Unit>().await() }
        port.playerInitialized = false
        val writes = port.volumeWrites
        owner.cancelPendingPauseRequest(resetVolumeToFull = true)

        assertEquals("released player", writes, port.volumeWrites)
        assertFalse(owner.isPendingPauseActive())
    }

    @Test
    fun `fade out leaves a released player, a zero duration and a silent player untouched`() = testScope.runTest {
        port.playing = true
        port.playerVolume = 0.8f
        port.playerInitialized = false
        owner.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 200L)
        port.playerInitialized = true
        owner.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 0L)
        assertEquals(0.8f, port.playerVolume, 0f)

        port.playerVolume = 0f
        val writes = port.volumeWrites
        owner.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 200L)

        assertEquals(writes, port.volumeWrites)
    }

    @Test
    fun `fade out stops writing once the player is released`() = testScope.runTest {
        port.playing = true
        port.playerVolume = 0.8f
        val fade = launch { owner.fadeOutCurrentPlaybackIfNeeded(enabled = true, fadeOutDurationMs = 200L) }
        runCurrent()
        val writes = port.volumeWrites

        port.playerInitialized = false
        advanceUntilIdle()

        assertTrue(fade.isCompleted)
        assertEquals(writes, port.volumeWrites)
    }

    @Test
    fun `route loss during a fade in cancels it and restores to full volume`() = testScope.runTest {
        port.playerVolume = 0f
        port.playerStarted.value = true
        owner.startFadeIn(fadeDurationMs = 200L)
        val fade = owner.volumeFadeJobForTest
        advanceTimeBy(60L)
        runCurrent()

        owner.suppressPlaybackForAudioRouteLoss("fade_in")

        assertTrue(fade?.isCancelled == true)
        assertEquals(1f, owner.audioRouteMuteRestoreVolume)
        assertEquals(0f, port.playerVolume, 0f)
    }

    @Test
    fun `route loss with an unreadable volume assumes full volume`() {
        port.volumeReadFailure = IllegalStateException("player released")

        owner.suppressPlaybackForAudioRouteLoss("unreadable")

        assertEquals(1f, owner.audioRouteMuteRestoreVolume)
        assertTrue(owner.audioRouteMuteSuppressedFlow.value)
        assertEquals(listOf("audio_route_mute_entered"), port.watchdogResets)
    }

    @Test
    fun `an explicit listener mute survives a later ordinary route loss`() {
        port.listenTogetherListener = true
        port.playerVolume = 0.5f
        owner.suppressPlaybackForAudioRouteLoss("listener")

        port.listenTogetherListener = false
        owner.suppressPlaybackForAudioRouteLoss("unplugged")

        assertTrue(owner.audioRouteMuteRequiresExplicitRestore)
        assertEquals(0.5f, owner.audioRouteMuteRestoreVolume)
    }

    private class FakePlaybackVolumePort(override val mainScope: CoroutineScope) : PlaybackVolumePort {
        lateinit var owner: PlaybackVolumeOwner
        var volumeWrites = 0
        var onVolumeWrite: (Float) -> Unit = {}
        var volumeReadFailure: RuntimeException? = null
        val playerStarted = MutableStateFlow(false)
        override var playerVolume: Float = 1f
            get() {
                volumeReadFailure?.let { throw it }
                return field
            }
            set(value) {
                volumeWrites++
                onVolumeWrite(value)
                field = value
            }
        var playerInitialized = true
        var casting = false
        var pendingMediaLoad = false
        var playing = false
        var playbackActive = false
        var listenTogetherListener = false
        val syncedPendingPauseStates = mutableListOf<Boolean>()
        val watchdogResets = mutableListOf<String>()
        val watchdogSchedules = mutableListOf<String>()

        override fun isPlayerInitialized(): Boolean = playerInitialized

        override fun runPlayerActionOnMainThread(action: () -> Unit) {
            if (playerInitialized) action()
        }

        override fun currentSongName(): String? = null

        override fun syncPlaybackControlPlayingState() {
            syncedPendingPauseStates += owner.isPendingPauseActive()
        }

        override fun isCastingActive(): Boolean = casting

        override fun isPendingMediaLoadActive(): Boolean = pendingMediaLoad

        override fun isPlaying(): Boolean = playing

        override suspend fun awaitPlayerPlaying() {
            playerStarted.first { it }
        }

        override fun isPlaybackActiveForRouteRestore(): Boolean = playbackActive

        override fun shouldMuteListenTogetherListenerForAudioRouteLoss(): Boolean = listenTogetherListener

        override fun resetRuntimeWatchdog(reason: String) {
            watchdogResets += reason
        }

        override fun scheduleRuntimeWatchdog(reason: String) {
            watchdogSchedules += reason
        }
    }
}
