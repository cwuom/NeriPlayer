package moe.ouom.neriplayer.core.player.audio.focus

import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.transport.PlaybackTransportOwner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36])
class StartupAudioFocusControllerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val shadowAudioManager: ShadowAudioManager = shadowOf(audioManager)

    @Before
    fun setUp() {
        StartupAudioFocusController.release("test_setup")
        shadowAudioManager.setIsMusicActive(false)
        shadowAudioManager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    @After
    fun tearDown() {
        StartupAudioFocusController.release("test_teardown")
    }

    @Test
    fun `idle preemption leaves existing music playing without requesting focus`() {
        shadowAudioManager.setIsMusicActive(true)

        refreshForeground()

        assertNull(shadowAudioManager.lastAudioFocusRequest)
        assertTrue(audioManager.isMusicActive)
    }

    @Test
    fun `idle preemption still takes media focus when no music is playing`() {
        refreshForeground()

        assertEquals(AudioManager.AUDIOFOCUS_GAIN, shadowAudioManager.lastAudioFocusRequest.durationHint)
    }

    @Test
    fun `other active playback blocks preemption even without music stream activity`() {
        shadowAudioManager.setActivePlaybackConfigurationsFor(
            listOf(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        )

        refreshForeground()

        assertNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `active external playback releases an existing idle focus lease`() {
        refreshForeground()
        val firstRequest = shadowAudioManager.lastAudioFocusRequest
        shadowAudioManager.setIsMusicActive(true)

        refreshForeground()

        assertSame(firstRequest, shadowAudioManager.lastAudioFocusRequest)
        assertSame(firstRequest.audioFocusRequest, shadowAudioManager.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun `playback state query failure skips idle preemption`() {
        val unavailableAudioContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getSystemService(name: String): Any? {
                check(name != AUDIO_SERVICE) { "Audio service unavailable" }
                return super.getSystemService(name)
            }
        }

        refreshForeground(context = unavailableAudioContext)

        assertNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `foreground refresh does not reclaim focus after another player starts`() {
        refreshForeground()
        val firstRequest = shadowAudioManager.lastAudioFocusRequest
        firstRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        shadowAudioManager.setIsMusicActive(true)

        refreshForeground()

        assertSame(firstRequest, shadowAudioManager.lastAudioFocusRequest)
        assertNotNull(shadowAudioManager.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun `a later idle refresh can preempt after external music stops`() {
        shadowAudioManager.setIsMusicActive(true)
        refreshForeground()
        assertNull(shadowAudioManager.lastAudioFocusRequest)

        shadowAudioManager.setIsMusicActive(false)
        refreshForeground()

        assertNotNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `active player transport leaves focus to playback`() {
        refreshForeground(transportActive = true)

        assertNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `mixed playback never preempts focus`() {
        refreshForeground(allowMixedPlayback = true)

        assertNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `disabled preemption never requests focus`() {
        refreshForeground(enabled = false)

        assertNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `active USB exclusive playback still acquires its focus guard`() {
        shadowAudioManager.setIsMusicActive(true)

        refreshForeground(usbExclusiveNativeActive = true, transportActive = true)

        assertNotNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `starting USB transport still requests playback focus while music is active`() {
        shadowAudioManager.setIsMusicActive(true)

        assertTrue(
            StartupAudioFocusController.acquireUsbExclusiveTransportFocus(
                context = context,
                enabled = true,
                reason = "test_playback"
            )
        )

        assertNotNull(shadowAudioManager.lastAudioFocusRequest)
    }

    @Test
    fun `USB playback pauses when another app takes focus and resumes when it is returned`() = withTransportOwner { owner ->
        refreshForeground(usbExclusiveNativeActive = true, transportActive = true)
        val listener = shadowAudioManager.lastAudioFocusRequest.listener

        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        verify(owner).pauseForUsbFocusLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        verify(owner, never()).resumeAfterUsbFocusReturn()

        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        verify(owner).resumeAfterUsbFocusReturn()

        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        verify(owner).pauseForUsbFocusLoss(AudioManager.AUDIOFOCUS_LOSS)
    }

    @Test
    fun `USB focus counts as held only while the USB request owns it`() = withTransportOwner {
        refreshForeground()
        assertFalse(StartupAudioFocusController.holdsUsbExclusiveFocus())

        refreshForeground(usbExclusiveNativeActive = true, transportActive = true)
        assertTrue(StartupAudioFocusController.holdsUsbExclusiveFocus())

        shadowAudioManager.lastAudioFocusRequest.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(StartupAudioFocusController.holdsUsbExclusiveFocus())
    }

    @Test
    fun `ducking request does not pause USB playback`() = withTransportOwner { owner ->
        val change = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        refreshForeground(usbExclusiveNativeActive = true, transportActive = true)

        shadowAudioManager.lastAudioFocusRequest.listener.onAudioFocusChange(change)

        verify(owner).markUsbFocusDisrupted(change)
        verify(owner, never()).pauseForUsbFocusLoss(change)
    }

    @Test
    fun `stopped USB transport keeps its request only while focus is expected back`() = withTransportOwner { owner ->
        refreshForeground(usbExclusiveNativeActive = true, transportActive = true)
        val request = shadowAudioManager.lastAudioFocusRequest
        `when`(owner.isAwaitingUsbFocusReturn()).thenReturn(true)

        StartupAudioFocusController.releaseUnlessAwaitingReturn("test_paused")
        refreshForeground()
        assertNull(shadowAudioManager.lastAbandonedAudioFocusRequest)
        assertSame(request, shadowAudioManager.lastAudioFocusRequest)

        `when`(owner.isAwaitingUsbFocusReturn()).thenReturn(false)
        StartupAudioFocusController.releaseUnlessAwaitingReturn("test_paused")
        assertSame(request.audioFocusRequest, shadowAudioManager.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun `explicit release drops the USB request even while focus is expected back`() = withTransportOwner { owner ->
        refreshForeground(usbExclusiveNativeActive = true, transportActive = true)
        val request = shadowAudioManager.lastAudioFocusRequest
        `when`(owner.isAwaitingUsbFocusReturn()).thenReturn(true)

        StartupAudioFocusController.release("test_usb_detached")
        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)

        assertSame(request.audioFocusRequest, shadowAudioManager.lastAbandonedAudioFocusRequest)
        verify(owner, never()).resumeAfterUsbFocusReturn()
    }

    private fun withTransportOwner(block: (PlaybackTransportOwner) -> Unit) {
        val session = PlayerManager.runtimeSession
        val previous = session.playbackTransportOwner
        val owner = mock(PlaybackTransportOwner::class.java)
        session.installForTest(playbackTransportOwner = owner)
        try {
            block(owner)
        } finally {
            StartupAudioFocusController.release("test_owner_restored")
            session.installForTest(playbackTransportOwner = previous)
        }
    }

    private fun refreshForeground(
        context: Context = this.context,
        enabled: Boolean = true,
        allowMixedPlayback: Boolean = false,
        usbExclusiveNativeActive: Boolean = false,
        transportActive: Boolean = false
    ) {
        StartupAudioFocusController.updateForForeground(
            context = context,
            enabled = enabled,
            allowMixedPlayback = allowMixedPlayback,
            usbExclusivePlayback = usbExclusiveNativeActive,
            usbExclusiveNativeActive = usbExclusiveNativeActive,
            transportActive = transportActive,
            reason = "test_foreground"
        )
    }
}
