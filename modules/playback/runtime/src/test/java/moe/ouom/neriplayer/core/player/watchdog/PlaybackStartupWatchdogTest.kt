package moe.ouom.neriplayer.core.player.watchdog

import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackStartupWatchdogTest {

    private class Harness(scope: TestScope) {
        private val clock = { scope.testScheduler.currentTime }
        val port = FakePlaybackWatchdogPort(scope.backgroundScope)
        val attempt = PlaybackAttemptOwner(Any(), clock)
        val runtime = PlaybackRuntimeWatchdog(port, attempt, clock)
        val watchdog = PlaybackStartupWatchdog(port, attempt, runtime, clock)
        val requestToken = attempt.advanceRequestToken()

        init {
            port.fake.playbackState = Player.STATE_BUFFERING
            port.fake.playWhenReady = true
            port.fake.bufferedDurationMs = 3_000L
        }
    }

    private fun TestScope.harness() = Harness(this)

    @Test
    fun `remote buffering that stays put is switched or refreshed after the hard timeout`() = runTest {
        val h = harness()

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_REMOTE_TIMEOUT_MS)
        assertEquals("early check must not fire while the buffer covers the grace window", 0, h.watchdog.recoveryAttempts)
        assertTrue(h.port.calls.isEmpty())

        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()

        assertEquals(1, h.watchdog.recoveryAttempts)
        assertEquals(
            listOf(
                "switch(startup_stall,invalidate=false,token=${h.requestToken})",
                "refresh(startup_stall_BUFFERING,position=0,source=LOCAL,stableQuality=null,cache=null)"
            ),
            h.port.calls
        )
    }

    @Test
    fun `growing buffer keeps postponing the hard timeout`() = runTest {
        val h = harness()

        h.watchdog.schedule("media_resolved")
        repeat(10) {
            testScheduler.advanceTimeBy(1_500L)
            h.port.fake.bufferedDurationMs += 500L
            testScheduler.runCurrent()
        }

        assertEquals("calls=${h.port.calls}", 0, h.watchdog.recoveryAttempts)
        assertTrue(h.watchdog.isRunning())
    }

    @Test
    fun `ready playback that never starts restarts the system output and rearms`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY

        h.watchdog.schedule("state_ready")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_READY_EARLY_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(1, h.watchdog.recoveryAttempts)
        assertEquals(listOf("pause", "playWhenReady=true", "play"), h.port.fake.commands)
        assertTrue("restart must schedule a fresh watchdog", h.watchdog.isRunning())
        assertTrue(h.port.calls.isEmpty())
    }

    @Test
    fun `first stall on an offline cache url refreshes and invalidates that cache entry`() = runTest {
        val h = harness()
        h.port.mediaUrl = "http://offline.cache/bili-1-2-hires"
        h.port.fake.positionMs = 300L

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(
            listOf("refresh(startup_stall_offline_cache,position=300,source=LOCAL,stableQuality=null,cache=bili-1-2-hires)"),
            h.port.calls
        )
    }

    @Test
    fun `youtube stall refresh asks for the stable recovery quality`() = runTest {
        val h = harness()
        h.port.youtubeTrack = true

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_YOUTUBE_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        val refresh = h.port.calls.last()
        assertTrue(refresh, refresh.startsWith("refresh(startup_stall_BUFFERING"))
        assertFalse(refresh, refresh.contains("stableQuality=null"))
    }

    @Test
    fun `local songs use the short timeout and advance the queue instead of refreshing`() = runTest {
        val h = harness()
        h.port.localSong = true

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_LOCAL_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(
            listOf("switch(startup_stall,invalidate=false,token=${h.requestToken})", "advance(startup_stall)"),
            h.port.calls
        )
        assertEquals(1, h.attempt.consecutivePlayFailures)
    }

    @Test
    fun `too many recoveries count a failure and advance`() = runTest {
        val h = harness()
        h.watchdog.overrideForTest { copy(recoveryAttempts = PlayerManager.STARTUP_STALL_MAX_RECOVERY_ATTEMPTS) }

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(listOf("advance(startup_stall)"), h.port.calls)
        assertEquals(1, h.attempt.consecutivePlayFailures)
    }

    @Test
    fun `usb exclusive stall resets runtime tracking and rearms after native recovery`() = runTest {
        val h = harness()
        h.port.usbExclusiveEnabled = true
        h.port.usbRecoveryScheduled = true
        h.port.fake.positionMs = 200L
        h.port.fake.bufferedDurationMs = 1_000L
        h.attempt.resetProgressBaseline(50L)
        val runtimeToken = h.runtime.snapshotForTest().token

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_USB_EARLY_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(listOf("usb(startup_zero_progress,force=true)"), h.port.calls)
        assertEquals(200L, h.attempt.progressBaselinePositionMs)
        assertEquals(runtimeToken + 1L, h.runtime.snapshotForTest().token)
        assertTrue(h.watchdog.isRunning())
    }

    @Test
    fun `usb native output with queued work counts as an early stall`() = runTest {
        val h = harness()
        h.port.usbExclusiveEnabled = true
        h.port.mixedPlaybackAllowed = true
        h.port.fake.bufferedDurationMs = 30_000L
        h.port.usbAudioPathState = UsbExclusiveAudioPathState(
            requestedPath = UsbExclusiveAudioPathState.REQUESTED_NATIVE_USB
        )
        h.port.usbNativeState = UsbExclusiveNativeState(queuedAudioFrames = 512L)

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_USB_EARLY_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(1, h.watchdog.recoveryAttempts)
        assertEquals(
            "mixed playback skips usb recovery and falls through to the candidate switch",
            "switch(startup_stall,invalidate=false,token=${h.requestToken})",
            h.port.calls.first()
        )
    }

    @Test
    fun `offloaded track buffering at the start disables offload and re-prepares in place`() = runTest {
        val h = harness()
        h.port.requiresPcm = false

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertTrue(h.port.offloadFallbackActive)
        assertEquals(listOf("offload(startup_stall_offload_fallback)"), h.port.calls)
        assertEquals(listOf("stop", "seekTo(0,0)", "prepare", "playWhenReady=true"), h.port.fake.commands)
        assertTrue(h.watchdog.isRunning())
    }

    @Test
    fun `cancel and a newer request token both stop a pending watchdog`() = runTest {
        val h = harness()

        h.watchdog.schedule("media_resolved")
        h.watchdog.cancel("user_pause")
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()
        assertFalse(h.watchdog.isRunning())

        h.watchdog.schedule("media_resolved")
        h.attempt.advanceRequestToken()
        testScheduler.advanceTimeBy(PlayerManager.STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(0, h.watchdog.recoveryAttempts)
        assertTrue(h.port.calls.isEmpty())
    }

    @Test
    fun `nothing is watched once progress was reported or while media is still loading`() = runTest {
        val h = harness()
        h.attempt.markProgressAdvanceReported()
        h.watchdog.schedule("state_buffering")
        assertFalse(h.watchdog.isRunning())

        h.attempt.resetProgressBaseline(0L)
        h.attempt.beginMediaLoad(0L)
        h.watchdog.schedule("state_buffering")
        assertFalse(h.watchdog.isRunning())

        h.attempt.finishPendingMediaLoad()
        h.port.resumeRequested = false
        h.watchdog.schedule("state_buffering")
        assertFalse(h.watchdog.isRunning())

        h.port.resumeRequested = true
        h.watchdog.schedule("state_buffering")
        assertTrue(h.watchdog.isRunning())
    }

    @Test
    fun `ready at the start without playing is unhealthy and progress needs the baseline`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        assertTrue(h.watchdog.isReadyAtStartUnhealthy())

        h.port.fake.isPlaying = true
        assertFalse(h.watchdog.isReadyAtStartUnhealthy())

        h.attempt.resetProgressBaseline(1_000L)
        h.port.fake.positionMs = 1_000L + PlayerManager.STARTUP_STALL_POSITION_TOLERANCE_MS
        assertFalse(h.watchdog.isPlaybackActuallyAdvancing())
        h.port.fake.positionMs += 1L
        assertTrue(h.watchdog.isPlaybackActuallyAdvancing())

        h.port.playerInitialized = false
        assertFalse(h.watchdog.isPlaybackActuallyAdvancing())
        assertFalse(h.watchdog.isReadyAtStartUnhealthy())
    }
}
