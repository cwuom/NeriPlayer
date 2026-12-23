package moe.ouom.neriplayer.core.player.lifecycle.runtime

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.audio.effects.AudioOutputRouteMonitor
import moe.ouom.neriplayer.core.player.runtime.stats.PlaybackStatsOwner
import moe.ouom.neriplayer.core.player.usb.recovery.UsbExclusiveLivenessOwner
import moe.ouom.neriplayer.core.player.usb.recovery.UsbExclusiveLivenessPort
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackIntent
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackOwner
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackPort
import moe.ouom.neriplayer.core.player.usb.route.UsbRouteTransitionOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbSinkRouteOwner
import moe.ouom.neriplayer.core.player.usb.route.UsbSinkRoutePort
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlayerRuntimeSessionTest {
    private val main = StandardTestDispatcher()
    private val port = RecordingPort()
    private val statsScopes = mutableListOf<CoroutineScope>()
    private val statsOwners = mutableListOf<PlaybackStatsOwner>()
    private lateinit var session: PlayerRuntimeSession

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
        session = PlayerRuntimeSession(port) { scope ->
            statsScopes += scope
            mock(PlaybackStatsOwner::class.java).also { statsOwners += it }
        }
    }

    @After
    fun tearDown() {
        session.mainScope.cancel()
        session.ioScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `the initial statistics owner runs on the initial io scope`() {
        assertEquals(listOf(session.ioScope), statsScopes)
        assertSame(statsOwners.single(), session.playbackStatsOwner)
    }

    @Test
    fun `opening scopes rebinds long lived owners to fresh scopes`() {
        val previousIo = session.ioScope
        val previousMain = session.mainScope
        val sound = session.playbackSoundOwner
        val transport = session.playbackTransportOwner
        val quality = session.playbackQualityOwner
        val effects = mock(AudioEffectsOwner::class.java)

        session.openScopes(effects)

        assertNotSame(previousIo, session.ioScope)
        assertNotSame(previousMain, session.mainScope)
        assertTrue("opening new scopes must not cancel the previous ones", previousIo.isActive && previousMain.isActive)
        verify(effects).rebindScope(session.ioScope)
        assertSame(sound, session.playbackSoundOwner)
        assertSame(transport, session.playbackTransportOwner)
        assertSame(quality, session.playbackQualityOwner)
        assertEquals("statistics owner is rebuilt in the second step only", 1, statsOwners.size)
    }

    @Test
    fun `rebuilding owners carries USB state across engines`() {
        val ownerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val intent = UsbInterruptedPlaybackIntent(2, 30_000L, 7L, "detached", 99L)
        val transition = UsbRouteTransitionOwner(ownerScope, {}, initialGeneration = 5L, initialRecoveryAttempts = 2)
        var openGateCancelled = false
        transition.launchOpenGatePlayback {
            try {
                awaitCancellation()
            } finally {
                openGateCancelled = true
            }
        }
        transition.beginSettingToggle(hasMediaToReconfigure = true, enabled = true)
        session.installForTest(
            usbExclusiveLivenessOwner = UsbExclusiveLivenessOwner(
                ownerScope, mock(UsbExclusiveLivenessPort::class.java), initialForeground = false
            ),
            usbInterruptedPlaybackOwner = UsbInterruptedPlaybackOwner(
                ownerScope, mock(UsbInterruptedPlaybackPort::class.java), initialIntent = intent
            ),
            usbSinkRouteOwner = UsbSinkRouteOwner(
                ownerScope, mock(UsbSinkRoutePort::class.java), { 0L },
                initialPendingPreferenceReconfiguration = true,
                initialLastReconfiguredAtMs = 1_234L
            ),
            usbRouteTransitionOwner = transition
        )
        val systemRoute = session.usbSystemAudioRouteOwner
        val playbackRoute = session.usbPlaybackRouteOwner
        val deviceRoute = session.audioDeviceRouteOwner
        session.openScopes(mock(AudioEffectsOwner::class.java))

        session.rebuildScopedOwners()

        assertFalse("foreground state must survive the rebuild", session.usbExclusiveLivenessOwner.appInForeground)
        assertEquals(intent, session.usbInterruptedPlaybackOwner.intent)
        assertTrue(session.usbSinkRouteOwner.pendingPreferenceReconfiguration)
        assertEquals(1_234L, session.usbSinkRouteOwner.lastReconfiguredAtMs)
        assertNotSame(transition, session.usbRouteTransitionOwner)
        assertEquals(5L, session.usbRouteTransitionOwner.generation)
        assertEquals(2, session.usbRouteTransitionOwner.recoveryAttempts)
        assertTrue("old route jobs must be cancelled", openGateCancelled)
        assertFalse("old toggle state must be cleared", transition.toggleActive)
        assertEquals(listOf(statsScopes.first(), session.ioScope), statsScopes)
        assertSame(statsOwners.last(), session.playbackStatsOwner)
        assertNotSame(systemRoute, session.usbSystemAudioRouteOwner)
        assertNotSame(playbackRoute, session.usbPlaybackRouteOwner)
        assertNotSame(deviceRoute, session.audioDeviceRouteOwner)
        ownerScope.cancel()
    }

    @Test
    fun `initial and rebuilt transition owners report toggle timeouts through the port`() {
        session.usbRouteTransitionOwner.beginSettingToggle(hasMediaToReconfigure = true, enabled = true)
        main.scheduler.advanceUntilIdle()
        assertEquals(listOf("usb_toggle_timeout"), port.toggleTimeouts)

        session.rebuildScopedOwners()
        session.usbRouteTransitionOwner.beginSettingToggle(hasMediaToReconfigure = true, enabled = false)
        main.scheduler.advanceUntilIdle()

        assertEquals(listOf("usb_toggle_timeout", "usb_toggle_timeout"), port.toggleTimeouts)
    }

    @Test
    fun `sleep timer expiry pauses through the port and cancels the current timer`() {
        val timer = session.sleepTimerManager

        timer.startFinishCurrent()
        assertEquals(SleepTimerMode.FINISH_CURRENT, timer.timerState.value.mode)
        assertEquals(1, port.sleepTimerStateChanges)

        timer.startCountdown(0)
        main.scheduler.advanceUntilIdle()

        assertEquals(1, port.sleepTimerPauses)
        assertFalse(timer.timerState.value.isActive)
        assertTrue("expiry must notify the state change, got ${port.sleepTimerStateChanges}", port.sleepTimerStateChanges >= 3)
    }

    @Test
    fun `sleep timer expiry withdraws a pending resume before pausing`() {
        var resumeStillPending: Boolean? = null
        port.onSleepTimerPause = { resumeStillPending = session.usbRouteTransitionOwner.takeResumeAfterDisable() }
        session.usbRouteTransitionOwner.beginUiToggle(targetEnabled = false, resumePlayback = true)

        session.sleepTimerManager.startCountdown(0)
        main.scheduler.advanceUntilIdle()

        assertEquals(false, resumeStillPending)
    }

    @Test
    fun `recreating the sleep timer replaces the instance`() {
        val previous = session.sleepTimerManager
        previous.startFinishPlaylist()

        session.recreateSleepTimer()

        assertNotSame(previous, session.sleepTimerManager)
        assertFalse(session.sleepTimerManager.timerState.value.isActive)
        assertTrue("the replaced timer is not cancelled", previous.timerState.value.isActive)
    }

    @Test
    fun `audio output monitor is replaced on start and cleared on stop`() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        session.startAudioOutputRouteMonitor(AudioOutputRouteMonitor(app) {})
        val first = session.audioOutputRouteMonitor
        assertNotNull(first)
        session.startAudioOutputRouteMonitor(AudioOutputRouteMonitor(app) {})
        assertNotSame(first, session.audioOutputRouteMonitor)

        session.stopAudioOutputRouteMonitor()
        assertNull(session.audioOutputRouteMonitor)
        session.stopAudioOutputRouteMonitor()
        assertNull(session.audioOutputRouteMonitor)
    }

    @Test
    fun `releasing scopes cancels the main scope and the statistics scope`() {
        val mainScope = session.mainScope

        session.releaseScopes()

        assertFalse(mainScope.isActive)
        verify(session.playbackStatsOwner).cancelSharedScopeAfterWrites()
    }

    private class RecordingPort : PlayerRuntimeSessionPort {
        val toggleTimeouts = mutableListOf<String>()
        var sleepTimerPauses = 0
        var sleepTimerStateChanges = 0
        var onSleepTimerPause: () -> Unit = {}

        override fun onUsbToggleTimeout(reason: String) {
            toggleTimeouts += reason
        }

        override fun pauseForSleepTimer() {
            sleepTimerPauses += 1
            onSleepTimerPause()
        }

        override fun onSleepTimerStateChanged() {
            sleepTimerStateChanges += 1
        }
    }
}
