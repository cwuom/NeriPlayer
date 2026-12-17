package moe.ouom.neriplayer.core.player.watchdog

import moe.ouom.neriplayer.core.player.STARTUP_STALL_BUFFERING_EARLY_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_LOCAL_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_MAX_RECOVERY_ATTEMPTS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_POSITION_TOLERANCE_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_READY_EARLY_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_REMOTE_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_USB_EARLY_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_YOUTUBE_DEEP_SEEK_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.STARTUP_STALL_YOUTUBE_TIMEOUT_MS
import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.`when`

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

    /** USB 独占且已就绪：早检在 USB 时限到点就会触发恢复 */
    private fun TestScope.readyUsbHarness() = harness().apply {
        port.fake.playbackState = Player.STATE_READY
        port.usbExclusiveEnabled = true
    }

    private fun case(name: String, setup: Harness.() -> Unit) = name to setup

    private fun TestScope.stallAt(timeoutMs: Long) {
        testScheduler.advanceTimeBy(timeoutMs + 1L)
        testScheduler.runCurrent()
    }

    private data class UsbCase(
        val name: String,
        val path: UsbExclusiveAudioPathState,
        val native: UsbExclusiveNativeState,
        val earlyStall: Boolean
    )

    @Test
    fun `remote buffering that stays put is switched or refreshed after the hard timeout`() = runTest {
        val h = harness()

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS)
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
        testScheduler.advanceTimeBy(STARTUP_STALL_READY_EARLY_TIMEOUT_MS + 1L)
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
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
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
        testScheduler.advanceTimeBy(STARTUP_STALL_YOUTUBE_TIMEOUT_MS + 1L)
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
        testScheduler.advanceTimeBy(STARTUP_STALL_LOCAL_TIMEOUT_MS + 1L)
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
        h.watchdog.overrideForTest { copy(recoveryAttempts = STARTUP_STALL_MAX_RECOVERY_ATTEMPTS) }

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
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
        testScheduler.advanceTimeBy(STARTUP_STALL_USB_EARLY_TIMEOUT_MS + 1L)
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
        testScheduler.advanceTimeBy(STARTUP_STALL_USB_EARLY_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()

        assertEquals(1, h.watchdog.recoveryAttempts)
        assertEquals(
            "mixed playback skips usb recovery and falls through to the candidate switch",
            "switch(startup_stall,invalidate=false,token=${h.requestToken})",
            h.port.calls.first()
        )
    }

    @Test
    fun `confirmed offload stuck in ready retries PCM at the resume point before touching the cache`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        h.port.fake.positionMs = 12_345L
        h.port.offloaded = true
        h.port.requiresPcm = false
        h.port.mediaUrl = "http://offline.cache/bili-1-2-hires"
        h.watchdog.schedule("state_ready")
        stallAt(STARTUP_STALL_READY_EARLY_TIMEOUT_MS)
        assertEquals(listOf("offload(startup_stall_offload_fallback)"), h.port.calls)
        assertEquals(listOf("stop", "seekTo(0,12345)", "prepare", "playWhenReady=true"), h.port.fake.commands)
        assertEquals(12_345L, h.attempt.progressBaselinePositionMs)
        assertTrue(h.watchdog.isRunning())
    }

    @Test
    fun `a second stall after confirmed offload still repairs the offline cache exactly once`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        h.port.fake.positionMs = 24_000L
        h.port.offloaded = true
        h.port.requiresPcm = false
        h.port.mediaUrl = "http://offline.cache/bili-1-2-hires"
        h.watchdog.schedule("resume")
        stallAt(STARTUP_STALL_READY_EARLY_TIMEOUT_MS)
        assertEquals(listOf("offload(startup_stall_offload_fallback)"), h.port.calls)
        h.port.offloaded = false
        stallAt(STARTUP_STALL_REMOTE_TIMEOUT_MS)
        val repair = "refresh(startup_stall_offline_cache,position=24000,source=LOCAL,stableQuality=null,cache=bili-1-2-hires)"
        assertEquals(listOf("offload(startup_stall_offload_fallback)", repair), h.port.calls)
        h.watchdog.schedule("refresh_failed")
        stallAt(STARTUP_STALL_REMOTE_TIMEOUT_MS)
        assertEquals(1, h.port.calls.count { it == repair })
    }

    @Test
    fun `a stale offload report cannot keep the same request in a PCM retry loop`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        h.port.offloaded = true
        h.port.requiresPcm = false
        h.port.mediaUrl = "http://offline.cache/bili-1-2-hires"
        val before = h.watchdog.snapshotForTest()
        h.watchdog.schedule("resume")
        stallAt(STARTUP_STALL_READY_EARLY_TIMEOUT_MS)
        h.port.offloadFallbackActive = false
        stallAt(STARTUP_STALL_REMOTE_TIMEOUT_MS)
        assertEquals(1, h.port.calls.count { it.startsWith("offload(") })
        assertEquals(1, h.port.calls.count { it.startsWith("refresh(startup_stall_offline_cache") })
        h.watchdog.restoreForTest(before)
        assertEquals(before, h.watchdog.snapshotForTest())
    }

    @Test
    fun `confirmed PCM buffering does not disable offload for future playback`() = runTest {
        val h = harness()
        h.port.offloaded = false
        h.port.requiresPcm = false
        h.port.switchCandidateResult = true
        h.watchdog.schedule("media_resolved")
        stallAt(STARTUP_STALL_REMOTE_TIMEOUT_MS)
        assertFalse(h.port.offloadFallbackActive)
        assertTrue(h.port.fake.commands.isEmpty())
        assertEquals(listOf("switch(startup_stall,invalidate=false,token=${h.requestToken})"), h.port.calls)
    }

    @Test
    fun `an audio focus wait does not trigger a forced playback restart`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        h.port.offloaded = true
        h.port.requiresPcm = false
        `when`(h.port.fake.player.playbackSuppressionReason)
            .thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
        h.watchdog.schedule("state_ready")
        stallAt(STARTUP_STALL_READY_EARLY_TIMEOUT_MS)
        assertTrue(h.port.fake.commands.isEmpty())
        assertTrue(h.port.calls.isEmpty())

        `when`(h.port.fake.player.playbackSuppressionReason).thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
        h.watchdog.schedule("suppression_cleared")
        stallAt(STARTUP_STALL_READY_EARLY_TIMEOUT_MS)
        assertEquals(listOf("offload(startup_stall_offload_fallback)"), h.port.calls)
    }

    @Test
    fun `offloaded track buffering at the start disables offload and re-prepares in place`() = runTest {
        val h = harness()
        h.port.requiresPcm = false

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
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
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
        testScheduler.runCurrent()
        assertFalse(h.watchdog.isRunning())

        h.watchdog.schedule("media_resolved")
        h.attempt.advanceRequestToken()
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS + 1L)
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
        h.port.fake.positionMs = 1_000L + STARTUP_STALL_POSITION_TOLERANCE_MS
        assertFalse(h.watchdog.isPlaybackActuallyAdvancing(h.port.fake.positionMs))
        h.port.fake.positionMs += 1L
        assertTrue(h.watchdog.isPlaybackActuallyAdvancing(h.port.fake.positionMs))

        h.port.playerInitialized = false
        assertFalse(h.watchdog.isPlaybackActuallyAdvancing(h.port.fake.positionMs))
        assertFalse(h.watchdog.isReadyAtStartUnhealthy())
    }

    @Test
    fun `ready at the start is unhealthy only while asked to play near the start`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        assertTrue(h.watchdog.isReadyAtStartUnhealthy())

        h.port.fake.positionMs = STARTUP_STALL_POSITION_TOLERANCE_MS + 1L
        assertFalse("position past the start", h.watchdog.isReadyAtStartUnhealthy())

        h.port.fake.positionMs = 0L
        h.port.fake.playWhenReady = false
        assertFalse("paused by request", h.watchdog.isReadyAtStartUnhealthy())

        h.port.fake.playWhenReady = true
        h.port.fake.playbackState = Player.STATE_BUFFERING
        assertFalse("still buffering", h.watchdog.isReadyAtStartUnhealthy())
    }

    @Test
    fun `startup watch needs an initialized player that is starting the current song`() = runTest {
        listOf(
            case("manager not initialized") { port.initialized = false },
            case("player not initialized") { port.playerInitialized = false },
            case("no media item") { port.fake.mediaItem = null },
            case("not asked to play") { port.fake.playWhenReady = false },
            case("no current song") { port.song = null },
            case("player idle") { port.fake.playbackState = Player.STATE_IDLE }
        ).forEach { (name, setup) ->
            val h = harness().apply(setup)
            h.watchdog.schedule("state_buffering")
            assertFalse(name, h.watchdog.isRunning())
        }
    }

    @Test
    fun `expedited youtube seek shortens the timeout only while a seek target is pending`() = runTest {
        val deepSeek = harness()
        deepSeek.port.youtubeTrack = true
        deepSeek.port.expeditedYouTubeSeek = true
        deepSeek.port.pendingSeekPositionMs = 90_000L
        deepSeek.watchdog.schedule("seek")
        testScheduler.advanceTimeBy(STARTUP_STALL_YOUTUBE_DEEP_SEEK_TIMEOUT_MS)
        assertEquals(0, deepSeek.watchdog.recoveryAttempts)
        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertEquals("calls=${deepSeek.port.calls}", 1, deepSeek.watchdog.recoveryAttempts)

        val noTarget = harness()
        noTarget.port.youtubeTrack = true
        noTarget.port.expeditedYouTubeSeek = true
        noTarget.watchdog.schedule("seek")
        testScheduler.advanceTimeBy(STARTUP_STALL_YOUTUBE_TIMEOUT_MS)
        assertEquals(0, noTarget.watchdog.recoveryAttempts)
        testScheduler.advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertEquals("calls=${noTarget.port.calls}", 1, noTarget.watchdog.recoveryAttempts)
    }

    @Test
    fun `a request replaced after the early check ends the hard wait quietly`() = runTest {
        val h = harness()

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(STARTUP_STALL_BUFFERING_EARLY_TIMEOUT_MS + 1L)
        assertTrue("early check passes while the buffer covers the grace window", h.watchdog.isRunning())
        h.attempt.advanceRequestToken()
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS)

        assertFalse(h.watchdog.isRunning())
        assertEquals(0, h.watchdog.recoveryAttempts)
        assertTrue(h.port.calls.isEmpty())
    }

    @Test
    fun `playback that moves before the hard timeout is not recovered`() = runTest {
        val h = harness()

        h.watchdog.schedule("media_resolved")
        testScheduler.advanceTimeBy(STARTUP_STALL_BUFFERING_EARLY_TIMEOUT_MS + 1L)
        h.port.fake.positionMs = STARTUP_STALL_POSITION_TOLERANCE_MS + 1L
        testScheduler.advanceTimeBy(STARTUP_STALL_REMOTE_TIMEOUT_MS)

        assertFalse(h.watchdog.isRunning())
        assertEquals(0, h.watchdog.recoveryAttempts)
        assertTrue(h.port.calls.isEmpty())
    }

    @Test
    fun `usb early stall needs the native path selected and native work pending`() = runTest {
        listOf(
            UsbCase(
                "effective native path that is streaming",
                UsbExclusiveAudioPathState(effectivePath = UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB),
                UsbExclusiveNativeState(streaming = true),
                earlyStall = true
            ),
            UsbCase(
                "open player pcm session with buffered pcm",
                UsbExclusiveAudioPathState(),
                UsbExclusiveNativeState(source = "player_pcm", opened = true, pcmLevelBytes = 4_096L),
                earlyStall = true
            ),
            UsbCase(
                "requested native path without native work",
                UsbExclusiveAudioPathState(requestedPath = UsbExclusiveAudioPathState.REQUESTED_NATIVE_USB),
                UsbExclusiveNativeState(),
                earlyStall = false
            ),
            UsbCase(
                "player pcm session that is not open",
                UsbExclusiveAudioPathState(),
                UsbExclusiveNativeState(source = "player_pcm", streaming = true),
                earlyStall = false
            ),
            UsbCase(
                "system path while another native source streams",
                UsbExclusiveAudioPathState(),
                UsbExclusiveNativeState(streaming = true),
                earlyStall = false
            )
        ).forEach { usb ->
            val h = harness()
            h.port.usbExclusiveEnabled = true
            h.port.mixedPlaybackAllowed = true
            h.port.fake.bufferedDurationMs = 30_000L
            h.port.usbAudioPathState = usb.path
            h.port.usbNativeState = usb.native

            h.watchdog.schedule("media_resolved")
            stallAt(STARTUP_STALL_USB_EARLY_TIMEOUT_MS)

            assertEquals(usb.name, if (usb.earlyStall) 1 else 0, h.watchdog.recoveryAttempts)
            h.watchdog.cancel("case_done")
        }
    }

    @Test
    fun `offline cache is invalidated only on the first startup recovery`() = runTest {
        val h = harness()
        h.port.mediaUrl = OFFLINE_CACHE_URL
        h.watchdog.overrideForTest { copy(recoveryAttempts = 1) }

        h.watchdog.schedule("media_resolved")
        stallAt(STARTUP_STALL_REMOTE_TIMEOUT_MS)

        assertEquals(
            listOf(
                "switch(startup_stall,invalidate=false,token=${h.requestToken})",
                "refresh(startup_stall_BUFFERING,position=0,source=LOCAL,stableQuality=null,cache=null)"
            ),
            h.port.calls
        )
    }

    @Test
    fun `offline cache url of a local song is not refreshed`() = runTest {
        val h = harness()
        h.port.mediaUrl = OFFLINE_CACHE_URL
        h.port.localSong = true

        h.watchdog.schedule("media_resolved")
        stallAt(STARTUP_STALL_LOCAL_TIMEOUT_MS)

        assertEquals(
            listOf("switch(startup_stall,invalidate=false,token=${h.requestToken})", "advance(startup_stall)"),
            h.port.calls
        )
    }

    @Test
    fun `a successful candidate switch ends the startup recovery`() = runTest {
        val h = harness()
        h.port.switchCandidateResult = true

        h.watchdog.schedule("media_resolved")
        stallAt(STARTUP_STALL_REMOTE_TIMEOUT_MS)

        assertEquals(listOf("switch(startup_stall,invalidate=false,token=${h.requestToken})"), h.port.calls)
        assertEquals(0, h.attempt.consecutivePlayFailures)
    }

    @Test
    fun `usb recovery is skipped once the startup attempts are used up`() = runTest {
        val h = harness()
        h.port.usbExclusiveEnabled = true
        h.port.usbRecoveryScheduled = true
        h.port.fake.bufferedDurationMs = 1_000L
        h.watchdog.overrideForTest { copy(recoveryAttempts = STARTUP_STALL_MAX_RECOVERY_ATTEMPTS) }

        h.watchdog.schedule("media_resolved")
        stallAt(STARTUP_STALL_USB_EARLY_TIMEOUT_MS)

        assertEquals(listOf("advance(startup_stall)"), h.port.calls)
        assertEquals(1, h.attempt.consecutivePlayFailures)
    }

    @Test
    fun `usb recovery that is not scheduled falls through to the candidate switch`() = runTest {
        val h = harness()
        h.port.usbExclusiveEnabled = true
        h.port.fake.bufferedDurationMs = 1_000L

        h.watchdog.schedule("media_resolved")
        stallAt(STARTUP_STALL_USB_EARLY_TIMEOUT_MS)

        assertEquals(
            listOf(
                "usb(startup_zero_progress,force=true)",
                "switch(startup_stall,invalidate=false,token=${h.requestToken})",
                "refresh(startup_stall_BUFFERING,position=0,source=LOCAL,stableQuality=null,cache=null)"
            ),
            h.port.calls
        )
        assertFalse(h.watchdog.isRunning())
    }

    @Test
    fun `system output restart needs a ready player after usb recovery`() = runTest {
        listOf(
            case("player released") { port.playerInitialized = false },
            case("playback paused") { port.fake.playWhenReady = false },
            case("media item cleared") { port.fake.mediaItem = null }
        ).forEach { (name, changeDuringRecovery) ->
            val h = readyUsbHarness()
            h.port.onUsbRecovery = {
                h.port.usbExclusiveEnabled = false
                h.changeDuringRecovery()
            }

            h.watchdog.schedule("state_ready")
            stallAt(STARTUP_STALL_USB_EARLY_TIMEOUT_MS)

            assertTrue("$name: commands=${h.port.fake.commands}", h.port.fake.commands.isEmpty())
            assertEquals(
                name,
                listOf(
                    "usb(startup_zero_progress,force=true)",
                    "switch(startup_stall,invalidate=false,token=${h.requestToken})",
                    "refresh(startup_stall_READY,position=0,source=LOCAL,stableQuality=null,cache=null)"
                ),
                h.port.calls
            )
            assertFalse(name, h.watchdog.isRunning())
        }
    }

    @Test
    fun `offload fallback is skipped once usb recovery released the player or replaced the request`() = runTest {
        listOf(
            case("player released") { port.playerInitialized = false },
            case("request replaced") { attempt.advanceRequestToken() }
        ).forEach { (name, changeDuringRecovery) ->
            val h = readyUsbHarness()
            h.port.requiresPcm = false
            h.port.onUsbRecovery = {
                h.port.fake.playbackState = Player.STATE_BUFFERING
                h.changeDuringRecovery()
            }

            h.watchdog.schedule("state_ready")
            stallAt(STARTUP_STALL_USB_EARLY_TIMEOUT_MS)

            assertFalse(name, h.port.offloadFallbackActive)
            assertTrue("$name: commands=${h.port.fake.commands}", h.port.fake.commands.isEmpty())
            assertEquals(
                name,
                listOf(
                    "usb(startup_zero_progress,force=true)",
                    "switch(startup_stall,invalidate=false,token=${h.requestToken})",
                    "refresh(startup_stall_BUFFERING,position=0,source=LOCAL,stableQuality=null,cache=null)"
                ),
                h.port.calls
            )
        }
    }

    @Test
    fun `a system output restart queued for a replaced request does nothing`() = runTest {
        val h = readyUsbHarness()
        h.port.onUsbRecovery = {
            h.port.usbExclusiveEnabled = false
            h.attempt.advanceRequestToken()
        }

        h.watchdog.schedule("state_ready")
        stallAt(STARTUP_STALL_USB_EARLY_TIMEOUT_MS)

        assertEquals(1, h.watchdog.recoveryAttempts)
        assertEquals(listOf("usb(startup_zero_progress,force=true)"), h.port.calls)
        assertTrue("commands=${h.port.fake.commands}", h.port.fake.commands.isEmpty())
        assertFalse(h.watchdog.isRunning())
    }

    @Test
    fun `a failing system output restart does not rearm the watchdog`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        doThrow(IllegalStateException("sink released")).`when`(h.port.fake.player).pause()

        h.watchdog.schedule("state_ready")
        stallAt(STARTUP_STALL_READY_EARLY_TIMEOUT_MS)

        assertEquals(1, h.watchdog.recoveryAttempts)
        assertTrue("commands=${h.port.fake.commands}", h.port.fake.commands.isEmpty())
        assertTrue(h.port.calls.isEmpty())
        assertFalse(h.watchdog.isRunning())
    }

    @Test
    fun `system output restart is tried only on the first ready stall`() = runTest {
        val h = harness()
        h.port.fake.playbackState = Player.STATE_READY
        h.watchdog.overrideForTest { copy(recoveryAttempts = 1) }

        h.watchdog.schedule("state_ready")
        stallAt(STARTUP_STALL_READY_EARLY_TIMEOUT_MS)

        assertTrue("commands=${h.port.fake.commands}", h.port.fake.commands.isEmpty())
        assertEquals(
            listOf(
                "switch(startup_stall,invalidate=false,token=${h.requestToken})",
                "refresh(startup_stall_READY,position=0,source=LOCAL,stableQuality=null,cache=null)"
            ),
            h.port.calls
        )
    }

    @Test
    fun `a failed re-prepare after disabling offload falls through to the candidate switch`() = runTest {
        val h = harness()
        h.port.requiresPcm = false
        doThrow(IllegalStateException("codec released")).`when`(h.port.fake.player).stop()

        h.watchdog.schedule("media_resolved")
        stallAt(STARTUP_STALL_REMOTE_TIMEOUT_MS)

        assertTrue(h.port.offloadFallbackActive)
        assertEquals(
            listOf(
                "offload(startup_stall_offload_fallback)",
                "switch(startup_stall,invalidate=false,token=${h.requestToken})",
                "refresh(startup_stall_BUFFERING,position=0,source=LOCAL,stableQuality=null,cache=null)"
            ),
            h.port.calls
        )
        assertFalse(h.watchdog.isRunning())
    }

    private companion object {
        const val OFFLINE_CACHE_URL = "http://offline.cache/bili-1-2-hires"
    }
}
