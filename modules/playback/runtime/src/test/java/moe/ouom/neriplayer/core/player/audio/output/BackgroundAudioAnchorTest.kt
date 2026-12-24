package moe.ouom.neriplayer.core.player.audio.output

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.core.player.policy.usb.usbExclusiveBackgroundAudioAnchorSpecs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.any
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BackgroundAudioAnchorTest {
    private val anchor = BackgroundAudioAnchor("test")
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val track = mock(AudioTrack::class.java)
    private val released = CountDownLatch(1)

    init {
        `when`(track.state).thenReturn(AudioTrack.STATE_INITIALIZED)
        `when`(track.playState).thenReturn(AudioTrack.PLAYSTATE_PLAYING)
        doAnswer { released.countDown() }.`when`(track).release()
    }

    @Test
    fun stalledWriterStopsAndReleasesWithoutAnotherHeartbeat() = withTrack {
        val attempts = AtomicInteger()
        onWrite { _, _, _ -> if (attempts.incrementAndGet() > 10) -1 else 0 }
        assertTrue(anchor.start(context, "stalled"))
        assertTrue(released.await(3, TimeUnit.SECONDS))
        assertEquals(6, attempts.get())
        assertEquals("inactive", anchor.diagnosticSummary())
        assertEquals(0, BackgroundAudioAnchor.playingCount)
    }

    @Test
    fun partialWriteResumesAtTheCorrectFrameAndRechecksTheRoute() = withTrack {
        val speaker = device(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val headset = device(2, AudioDeviceInfo.TYPE_WIRED_HEADSET)
        `when`(track.routedDevice).thenReturn(speaker, headset)
        val writes = mutableListOf<Triple<Int, Int, Boolean>>()
        val done = CountDownLatch(1)
        onWrite { bytes, offset, count ->
            writes += Triple(offset, count, bytes.any { it != 0.toByte() })
            if (writes.size == 1) 4 else {
                done.countDown()
                -1
            }
        }
        assertTrue(anchor.start(context, "reroute"))
        assertTrue(done.await(3, TimeUnit.SECONDS))
        val size = writes.first().second
        assertEquals(listOf(Triple(0, size, true), Triple(4, size - 4, false)), writes)
    }

    @Test
    fun failedPauseStillReleasesAndRepeatedStopsAreSafe() = withTrack {
        val block = CountDownLatch(1)
        onWrite { _, _, _ ->
            block.await(3, TimeUnit.SECONDS)
            -1
        }
        doThrow(IllegalStateException("detached")).`when`(track).pause()
        try {
            assertTrue(anchor.start(context, "test"))
            anchor.stop("test")
            anchor.stop("again")
            verify(track).release()
        } finally {
            block.countDown()
        }
    }

    @Test
    fun unavailablePlaybackStateCannotCrashTheService() = withTrack {
        `when`(track.playState).thenThrow(IllegalStateException("lost"))
        assertFalse(anchor.start(context, "lost"))
        verify(track).release()
    }

    @Test
    fun unavailableAudioManagerDoesNotPreventSilenceOrLeakTheTrack() = withTrack {
        val restricted = mock(Context::class.java)
        `when`(restricted.applicationContext).thenReturn(restricted)
        `when`(restricted.getSystemService(AudioManager::class.java)).thenThrow(SecurityException())
        val usb = device(4, AudioDeviceInfo.TYPE_USB_DEVICE)
        `when`(track.routedDevice).thenReturn(usb)
        assertSilent(restricted)
    }

    @Test
    @Config(sdk = [36])
    fun mirroredSpeakerAndHeadsetStaySilent() = withTrack {
        val speaker = device(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        `when`(track.routedDevice).thenReturn(speaker)
        val bluetooth = device(2, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        `when`(track.routedDevices).thenReturn(listOf(speaker, bluetooth))
        assertSilent(context)
    }

    @Test
    fun rechecksExclusiveOwnershipWhenTheOutputListChangesWithoutAReroute() = withTrack {
        val usb = device(4, AudioDeviceInfo.TYPE_USB_DEVICE)
        val other = device(5, AudioDeviceInfo.TYPE_USB_HEADSET)
        val source = mock(Context::class.java)
        val manager = mock(AudioManager::class.java)
        `when`(source.applicationContext).thenReturn(source)
        `when`(source.getSystemService(AudioManager::class.java)).thenReturn(manager)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(usb), arrayOf(usb, other))
        `when`(track.routedDevice).thenReturn(usb)
        val written = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val active = mutableListOf<Boolean>()
        onWrite { bytes, _, count ->
            active += bytes.any { it != 0.toByte() }
            if (active.size == 1) {
                written.countDown()
                resume.await(3, TimeUnit.SECONDS)
                count
            } else {
                -1
            }
        }
        assertTrue(anchor.start(source, "start") { true })
        assertTrue(written.await(3, TimeUnit.SECONDS))
        assertTrue(anchor.start(source, "heartbeat") { true })
        resume.countDown()
        assertTrue(released.await(3, TimeUnit.SECONDS))
        assertEquals(listOf(true, false), active)
    }

    @Test
    fun aSoleUnrelatedUsbDeviceCannotAuthorizeTheCarrier() = withTrack {
        val source = mock(Context::class.java)
        val manager = mock(AudioManager::class.java)
        val routed = device(7, AudioDeviceInfo.TYPE_USB_HEADSET)
        val connected = device(8, AudioDeviceInfo.TYPE_USB_HEADSET)
        `when`(source.applicationContext).thenReturn(source)
        `when`(source.getSystemService(AudioManager::class.java)).thenReturn(manager)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(connected))
        `when`(track.routedDevice).thenReturn(routed)
        assertSilent(source)
    }

    @Test
    fun routeLossDuringAnIdReadFallsBackToSilence() = withTrack {
        val detached = device(1, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        `when`(detached.id).thenThrow(IllegalStateException("gone"))
        `when`(track.routedDevice).thenReturn(detached)
        assertSilent(context)
    }

    @Test
    fun losingTrackStateDuringCreationReleasesEveryRejectedTrack() = withTrack {
        `when`(track.state).thenThrow(IllegalStateException("unavailable"))
        assertFalse(anchor.start(context, "missing"))
        verify(track, times(usbExclusiveBackgroundAudioAnchorSpecs().size)).release()
    }

    @Test
    fun writeExceptionStopsTheWriterWithoutLeakingTheTrack() = withTrack {
        onWrite { _, _, _ -> error("lost track") }
        assertTrue(anchor.start(context, "exception"))
        assertTrue(released.await(3, TimeUnit.SECONDS))
        assertEquals("inactive", anchor.diagnosticSummary())
    }

    private fun assertSilent(source: Context) {
        val done = CountDownLatch(1)
        var silent = false
        onWrite { bytes, _, _ ->
            silent = bytes.all { it == 0.toByte() }
            done.countDown()
            -1
        }
        assertTrue(anchor.start(source, "test") { true })
        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertTrue(silent)
    }

    private fun device(id: Int, type: Int) = mock(AudioDeviceInfo::class.java).also {
        `when`(it.id).thenReturn(id)
        `when`(it.type).thenReturn(type)
    }

    private fun onWrite(action: (ByteArray, Int, Int) -> Int) {
        `when`(track.write(any(ByteArray::class.java), anyInt(), anyInt(), anyInt())).thenAnswer {
            action(it.getArgument(0), it.getArgument(1), it.getArgument(2))
        }
    }

    private fun withTrack(block: () -> Unit) {
        mockConstruction(AudioTrack.Builder::class.java, withSettings().defaultAnswer(RETURNS_SELF)) { builder, _ ->
            `when`(builder.build()).thenReturn(track)
        }.use {
            try {
                block()
            } finally {
                anchor.stop("cleanup")
            }
        }
    }
}
