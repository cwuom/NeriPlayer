package moe.ouom.neriplayer.core.player.debug

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackOwner
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackPort
import moe.ouom.neriplayer.core.player.usb.recovery.UsbInterruptedPlaybackSnapshot
import moe.ouom.neriplayer.core.player.usb.recovery.toReattachAvailability
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.playback.persistPlaybackPreferenceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UsbExclusiveDiagnosticsTest {
    private val usb = mock(UsbManager::class.java)
    private val audio = mock(AudioManager::class.java)
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        var rejectRegistration = false
        var listener: BroadcastReceiver? = null
        var listenerFilter: IntentFilter? = null
        override fun getApplicationContext(): Context = this
        override fun registerReceiver(
            receiver: BroadcastReceiver?,
            filter: IntentFilter?,
            broadcastPermission: String?,
            scheduler: Handler?,
            flags: Int
        ): Intent? {
            if (rejectRegistration) throw SecurityException("blocked")
            listener = receiver
            listenerFilter = filter
            return null
        }

        override fun unregisterReceiver(receiver: BroadcastReceiver) {
            check(listener === receiver)
            listener = null
            listenerFilter = null
        }

        override fun getSystemService(name: String): Any? = when (name) {
            USB_SERVICE -> usb
            AUDIO_SERVICE -> audio
            else -> super.getSystemService(name)
        }
    }

    @Test
    fun `auto mode neither selects nor requests permission for the first of two unclaimed DACs`() {
        val one = device(1, "First")
        val two = device(2, "Second")
        connect(one, two)
        outputs(output(1, "First"), output(2, "Second"))
        assertFalse(UsbExclusiveDiagnostics.ensureUsbPermissionIfNeeded(context, "test"))
        verify(usb, never()).requestPermission(any<UsbDevice>(), any())
        val snapshot = UsbExclusiveDiagnostics.snapshot(context)
        assertNull(snapshot.selectedUsbHostDevice)
        assertNull(snapshot.selectedUsbOutput)
        assertFalse(snapshot.canRequestPermission)
        assertFalse(snapshot.hasUsbPermission)
        assertEquals(2, snapshot.usbHostDevices.size)
    }

    @Test
    fun `permission for a keyboard is unrelated to the selected audio device`() {
        val dac = device(1, "DAC")
        val keyboard = device(2, "Keyboard", UsbConstants.USB_CLASS_HID)
        connect(keyboard, dac)
        `when`(usb.hasPermission(keyboard)).thenReturn(true)
        outputs(output(1, "DAC"))
        val snapshot = UsbExclusiveDiagnostics.snapshot(context)
        assertEquals("DAC", snapshot.selectedUsbHostDevice?.productName)
        assertFalse(snapshot.hasUsbPermission)
        assertTrue(snapshot.canRequestPermission)
    }

    @Test
    fun `unreadable USB hosts do not crash or make a different host selectable`() {
        val stale = device(1, "First")
        val live = device(2, "Second")
        connect(stale, live)
        outputs(output(2, "Second"))
        `when`(stale.interfaceCount).thenThrow(IllegalStateException("detached"))
        val snapshot = UsbExclusiveDiagnostics.snapshot(context)
        assertNull(snapshot.selectedUsbHostDevice)
        assertNull(snapshot.selectedUsbOutput)
        assertFalse(snapshot.canRequestPermission)
        assertEquals(listOf("Second"), snapshot.usbHostDevices.map { it.productName })
        assertFalse(snapshot.usbHostScanComplete)
        assertFalse(UsbExclusiveDiagnostics.ensureUsbPermissionIfNeeded(context, "test"))
        verify(usb, never()).requestPermission(any<UsbDevice>(), any())
    }

    @Test
    fun `failed audio query does not report that platform USB routing is disabled`() {
        connect(device(1, "DAC"))
        `when`(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenThrow(SecurityException("unavailable"))
        val snapshot = UsbExclusiveDiagnostics.snapshot(context)
        assertFalse(snapshot.systemUsbAudioRoutingAbsent)
        assertNull(snapshot.selectedUsbOutput)
        assertTrue(snapshot.canRequestPermission)
    }

    @Test
    fun `two permitted hosts with the same identity cannot claim a single system output`() {
        val one = device(1, "DAC")
        val two = device(2, "DAC")
        connect(one, two)
        outputs(output(1, "DAC"))
        `when`(usb.hasPermission(one)).thenReturn(true)
        `when`(usb.hasPermission(two)).thenReturn(true)
        val state = UsbExclusiveDiagnostics.snapshot(context)
        assertNull(state.selectedUsbHostDevice)
        assertNull(state.selectedUsbOutput)
        assertFalse(state.canRequestPermission)
        assertFalse(state.hasUsbPermission)
        assertFalse(UsbExclusiveDiagnostics.ensureUsbPermissionIfNeeded(context, "test"))
        verify(usb, never()).requestPermission(any<UsbDevice>(), any())
    }

    @Test
    fun `a unique permitted DAC stays selected when an unclaimed DAC is added`() {
        val active = device(2, "Active")
        connect(device(1, "Other"), active)
        outputs(output(2, "Active"))
        `when`(usb.hasPermission(active)).thenReturn(true)
        val snapshot = UsbExclusiveDiagnostics.snapshot(context)
        assertTrue(snapshot.usbHostScanComplete)
        assertEquals("Active", snapshot.selectedUsbHostDevice?.productName)
        assertTrue(snapshot.hasUsbPermission)
        assertFalse(snapshot.canRequestPermission)
        assertTrue(UsbExclusiveDiagnostics.ensureUsbPermissionIfNeeded(context, "test"))
        assertNull(context.listener)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun legacyUsbPathResumesInterruptedPlaybackAfterPermissionOnANewPort() = runTest {
        val legacyKey = "usb:7:8:dev_bus_usb_001_002"
        persistPlaybackPreferenceSnapshot(
            context,
            PlaybackPreferenceSnapshot(usbExclusivePlayback = true, usbExclusiveDeviceKey = legacyKey)
        )
        val port = mock(UsbInterruptedPlaybackPort::class.java)
        val state = mock(UsbInterruptedPlaybackSnapshot::class.java)
        `when`(state.usbEnabled).thenReturn(true)
        `when`(state.playerInitialized).thenReturn(true)
        `when`(state.resumeRequested).thenReturn(true)
        `when`(state.queueSize).thenReturn(2)
        `when`(port.snapshot()).thenReturn(state)
        `when`(port.reattachAvailability()).thenAnswer {
            UsbExclusiveDiagnostics.snapshot(context).toReattachAvailability()
        }
        val owner = UsbInterruptedPlaybackOwner(backgroundScope, port, nowElapsedMs = { 0L })
        owner.remember("device_lost", 1, 9_000L)
        val saved = checkNotNull(owner.intent)
        val dac = device(3, "")
        `when`(dac.deviceName).thenReturn("/dev/bus/usb/001/003")
        connect(dac)
        outputs(output(3, "USB-Audio - USB Device 0x07:0x08"))
        val snapshot = UsbExclusiveDiagnostics.snapshot(context)
        assertEquals("usb:7:8:@vidpid", snapshot.selectedDeviceKey)
        assertEquals("usb:7:8:@vidpid", snapshot.selectedUsbHostDevice?.deviceKey)
        assertTrue(snapshot.canRequestPermission)

        owner.scheduleResumeAfterDeviceAttach("attached")
        advanceTimeBy(750L)
        runCurrent()
        verify(port).requestPermission("usb_device_reattach:attached")
        verify(port, never()).resumeOnUsbRoute(saved)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        advanceTimeBy(1_000L)
        runCurrent()
        verify(port).resumeOnUsbRoute(saved)
        verify(port, never()).resumeOnSystemRoute(saved)
        assertNull(owner.intent)
    }

    @Test
    fun unnamedSelectionRejectsAnotherHostOfTheSameModelEvenIfOnlyOneHasPermission() {
        val dac = device(1, "")
        `when`(usb.hasPermission(dac)).thenReturn(true)
        outputs(output(1, "USB Device 0x07:0x08"))
        for (key in listOf("usb:7:8:dev_bus_usb_001_002", "usb:7:8:@vidpid")) {
            persistPlaybackPreferenceSnapshot(context, PlaybackPreferenceSnapshot(usbExclusiveDeviceKey = key))
            for (other in listOf(device(2, ""), device(3, "Named"))) {
                connect(dac, other)
                val snapshot = UsbExclusiveDiagnostics.snapshot(context)
                assertNull(snapshot.selectedUsbHostDevice)
                assertNull(snapshot.selectedUsbOutput)
                assertFalse(snapshot.canRequestPermission)
                assertFalse(UsbExclusiveDiagnostics.ensureUsbPermissionIfNeeded(context, "attached"))
            }
        }
        verify(usb, never()).requestPermission(any<UsbDevice>(), any())
    }

    @Test
    fun temporaryModelAmbiguityCannotGrantOrReplaceAnUnnamedDacRequest() {
        val dac = device(1, "")
        val other = device(2, "Named")
        var retries = 0
        val permissions = UsbPermissionRequests({ "usb:7:8:dev_bus_usb_001_002" }) { retries++ }
        connect(dac)
        assertFalse(permissions.ensure(context, "attached"))
        val receiver = checkNotNull(context.listener)
        connect(dac, other)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        assertFalse(permissions.ensure(context, "ambiguous"))
        assertEquals(receiver, context.listener)
        connect(dac)
        receiver.onReceive(context, result(requests().single(), dac))
        assertEquals(1, retries)
        assertNull(context.listener)
    }

    @Test
    fun reattachPollingKeepsTheFirstPermissionDialogUntilItAnswers() {
        val dac = device(1, "DAC")
        connect(dac)
        var retries = 0
        val permissions = UsbPermissionRequests({ "auto" }) { retries++ }
        assertFalse(permissions.ensure(context, "playback"))
        val receiver = checkNotNull(context.listener)
        val grant = result(requests().single(), dac)

        repeat(30) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
            assertFalse(permissions.ensure(context, "usb_device_reattach:attached"))
        }
        assertEquals(1, requests().size)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        receiver.onReceive(context, grant)
        receiver.onReceive(context, grant)
        assertEquals(1, retries)
        assertNull(context.listener)
    }

    @Test
    fun denialCooldownStartsAtTheAnswerEvenAfterALongDialog() {
        val dac = device(1, "DAC")
        connect(dac)
        val permissions = UsbPermissionRequests({ "auto" }) { error("denied") }
        permissions.ensure(context, "playback")
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        val denied = result(requests().single(), dac).putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
        checkNotNull(context.listener).onReceive(context, denied)
        assertNull(context.listener)
        assertFalse(permissions.ensure(context, "retry"))
        assertEquals(1, requests().size)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        assertFalse(permissions.ensure(context, "settings"))
        assertEquals(2, requests().size)
    }

    @Test
    fun detachingOnlyTheRequestedDacRetiresItsPendingPermission() {
        val dac = device(1, "DAC")
        connect(dac)
        var retries = 0
        val permissions = UsbPermissionRequests({ "auto" }) { retries++ }
        permissions.ensure(context, "playback")
        val receiver = checkNotNull(context.listener)
        val oldGrant = result(requests().single(), dac)
        assertTrue(checkNotNull(context.listenerFilter).hasAction(UsbManager.ACTION_USB_DEVICE_DETACHED))
        fun detach(device: UsbDevice) = Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)
            .putExtra(UsbManager.EXTRA_DEVICE, device)
        receiver.onReceive(context, detach(device(2, "Other")))
        assertEquals(receiver, context.listener)
        receiver.onReceive(context, detach(dac))
        assertNull(context.listener)
        permissions.ensure(context, "reconnected")
        assertEquals(2, requests().size)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        receiver.onReceive(context, oldGrant)
        assertEquals(0, retries)
        checkNotNull(context.listener).onReceive(context, result(requests().last(), dac))
        assertEquals(1, retries)
        assertNull(context.listener)
    }

    @Test
    fun temporaryAutoSelectionAmbiguityDoesNotLoseTheLiveRequest() {
        val dac = device(1, "DAC")
        connect(dac)
        var retries = 0
        val permissions = UsbPermissionRequests({ "auto" }) { retries++ }
        permissions.ensure(context, "first")
        val grant = result(requests().single(), dac)
        connect(dac, device(2, "Other"))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        assertFalse(permissions.ensure(context, "ambiguous"))
        connect(dac)
        assertFalse(permissions.ensure(context, "poll"))
        assertEquals(1, requests().size)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        checkNotNull(context.listener).onReceive(context, grant)
        assertEquals(1, retries)
        assertNull(context.listener)
    }

    @Test
    fun aFailedScanDoesNotRetireARequestButAMissingTargetDoes() {
        val dac = device(1, "DAC")
        connect(dac)
        val permissions = UsbPermissionRequests({ "auto" }) { error("unexpected retry") }
        permissions.ensure(context, "first")
        val receiver = checkNotNull(context.listener)
        `when`(usb.deviceList).thenThrow(IllegalStateException("service unavailable")).thenReturn(hashMapOf())
        assertFalse(permissions.ensure(context, "unreadable"))
        assertEquals(receiver, context.listener)
        assertFalse(permissions.ensure(context, "missing"))
        assertNull(context.listener)
        connect(dac)
        permissions.ensure(context, "reconnected")
        assertEquals(2, requests().size)
    }

    @Test
    fun aSuccessfulReplyWaitsForTheGrantToBecomeVisible() {
        val dac = device(1, "DAC")
        connect(dac)
        var retries = 0
        val permissions = UsbPermissionRequests({ "auto" }) { retries++ }
        permissions.ensure(context, "playback")
        val receiver = checkNotNull(context.listener)
        val reply = result(requests().single(), dac)
        receiver.onReceive(context, reply)
        assertEquals(0, retries)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        `when`(usb.hasPermission(dac)).thenReturn(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(1, retries)
        assertTrue(permissions.lastEvent?.granted == true)
        receiver.onReceive(context, reply)
        assertTrue(permissions.ensure(context, "settings"))
        assertEquals(1, retries)
        assertEquals(1, requests().size)
    }

    @Test
    fun aGrantSurvivesATemporarilyUnavailableDeviceListUntilTheNextCheck() {
        val dac = device(1, "DAC")
        connect(dac)
        var retries = 0
        val permissions = UsbPermissionRequests({ "auto" }) { retries++ }
        permissions.ensure(context, "playback")
        val reply = result(requests().single(), dac)
        `when`(usb.deviceList).thenThrow(SecurityException("service unavailable"))
            .thenReturn(hashMapOf(dac.deviceName to dac))
        checkNotNull(context.listener).onReceive(context, reply)
        assertEquals(0, retries)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        assertTrue(permissions.ensure(context, "settings"))
        assertEquals(1, retries)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(1, retries)
    }

    @Test
    fun verificationStopsWhenTheSystemNeverConfirmsTheGrant() {
        val dac = device(1, "DAC")
        connect(dac)
        val permissions = UsbPermissionRequests({ "auto" }) { error("unconfirmed grant") }
        permissions.ensure(context, "request")
        checkNotNull(context.listener).onReceive(context, result(requests().single(), dac))
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofSeconds(4))
        val calls = mockingDetails(usb).invocations.size
        main.idleFor(Duration.ofSeconds(30))
        assertEquals(calls, mockingDetails(usb).invocations.size)
        assertFalse(permissions.ensure(context, "retry"))
        assertEquals(2, requests().size)
    }

    @Test
    fun aDelayedGrantCannotResumeAnotherSelection() {
        val first = device(1, "First")
        val second = device(2, "Second")
        connect(first, second)
        var selection = "usb:7:8:first"
        val permissions = UsbPermissionRequests({ selection }) { error("wrong device") }
        permissions.ensure(context, "playback")
        checkNotNull(context.listener).onReceive(context, result(requests().single(), first))
        selection = "usb:7:8:second"
        `when`(usb.hasPermission(first)).thenReturn(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertFalse(permissions.ensure(context, "changed"))
        assertEquals(2, requests().size)
    }

    @Test
    fun `another permission query during grant delivery cannot consume the playback retry`() {
        val dac = device(1, "DAC")
        connect(dac)
        var retries = 0
        val permissions = UsbPermissionRequests({ "auto" }) { retries++ }
        assertFalse(permissions.ensure(context, "playback"))
        val receiver = checkNotNull(context.listener)
        val grant = result(requests().single(), dac)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        assertTrue(permissions.ensure(context, "settings"))
        receiver.onReceive(context, grant)
        receiver.onReceive(context, grant)
        assertTrue(permissions.ensure(context, "settings"))
        assertEquals(1, retries)
        assertNull(context.listener)
    }

    @Test
    fun diagnosticsAcceptAnAlsaShortNameOnlyWithAnUnambiguousHost() {
        val product = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 DAC"
        val active = device(1, product)
        connect(active)
        `when`(usb.hasPermission(active)).thenReturn(true)
        outputs(output(3, product.take(31)))
        assertEquals(3, UsbExclusiveDiagnostics.snapshot(context).selectedUsbOutput?.id)
        connect(active, device(2, product.take(31)))
        assertNull(UsbExclusiveDiagnostics.snapshot(context).selectedUsbOutput)
    }

    @Test
    fun `a system port with the ALSA driver prefix is reported as the selected output`() {
        val active = device(1, "CS43131 HIFI Audio")
        connect(active)
        `when`(usb.hasPermission(active)).thenReturn(true)
        outputs(output(3, "USB-Audio - CS43131 HIFI Audio"))
        val state = UsbExclusiveDiagnostics.snapshot(context)
        assertEquals(3, state.selectedUsbOutput?.id)
        assertEquals("USB-Audio - CS43131 HIFI Audio", state.selectedUsbOutput?.productName)
    }

    @Test
    fun `a different or indistinguishable host cannot lend an output to a permitted DAC`() {
        val active = device(2, "Active")
        `when`(usb.hasPermission(active)).thenReturn(true)
        for (name in listOf("Other", "Active", "")) {
            connect(device(1, name), active)
            outputs(output(1, name))
            val state = UsbExclusiveDiagnostics.snapshot(context)
            assertTrue(state.hasUsbPermission)
            assertEquals(active.deviceName, state.selectedUsbHostDevice?.deviceName)
            assertNull(state.selectedUsbOutput)
            assertFalse(state.systemUsbAudioRoutingAbsent)
        }
        connect(device(1, "Other"), active)
        outputs(output(2, "Active"))
        assertEquals(2, UsbExclusiveDiagnostics.snapshot(context).selectedUsbOutput?.id)
    }

    @Test
    fun `a failed receiver registration can retry and only a live grant resumes playback once`() {
        var retries = 0
        val permissions = UsbPermissionRequests({ "auto" }) { retries++ }
        val dac = device(1, "DAC")
        connect(dac)
        context.rejectRegistration = true
        assertFalse(permissions.ensure(context, "blocked"))
        assertNull(context.listener)
        verify(usb, never()).requestPermission(any<UsbDevice>(), any())
        context.rejectRegistration = false
        assertFalse(permissions.ensure(context, "test"))
        assertFalse(permissions.ensure(context, "duplicate"))
        val receiver = checkNotNull(context.listener)
        val reply = result(requests().single(), dac)
        `when`(usb.hasPermission(dac)).thenReturn(true)
        receiver.onReceive(context, reply)
        receiver.onReceive(context, reply)
        assertEquals(1, retries)
        assertTrue(permissions.lastEvent?.granted == true)
        assertNull(context.listener)
    }

    @Test
    fun `switching to an already permitted DAC retires the old request without replaying it`() {
        val first = device(1, "First")
        val second = device(2, "Second")
        connect(first, second)
        var key = "usb:7:8:first"
        var retries = 0
        val permissions = UsbPermissionRequests({ key }) { retries++ }
        assertFalse(permissions.ensure(context, "first"))
        val receiver = checkNotNull(context.listener)
        val old = result(requests().single(), first)
        key = "usb:7:8:second"
        `when`(usb.hasPermission(second)).thenReturn(true)
        assertTrue(permissions.ensure(context, "second"))
        assertNull(context.listener)
        `when`(usb.hasPermission(first)).thenReturn(true)
        receiver.onReceive(context, old)
        assertEquals(0, retries)
    }

    @Test
    fun `an outdated permission result cannot resume another selected DAC`() {
        val first = device(1, "First")
        val second = device(2, "Second")
        connect(first, second)
        var selection = "usb:7:8:first"
        var retries = 0
        val permissions = UsbPermissionRequests({ selection }) { retries++ }
        assertFalse(permissions.ensure(context, "first"))
        val old = result(requests().single(), first)
        selection = "usb:7:8:second"
        assertFalse(permissions.ensure(context, "second"))
        val receiver = checkNotNull(context.listener)
        `when`(usb.hasPermission(first)).thenReturn(true)
        receiver.onReceive(context, old)
        assertEquals(0, retries)
        assertEquals(receiver, context.listener)
        val current = result(requests().last(), second)
        `when`(usb.hasPermission(second)).thenReturn(true)
        receiver.onReceive(context, current)
        assertEquals(1, retries)
        assertNull(context.listener)
    }

    @Test
    fun `a grant extra cannot replace system permission and preserves the denial cooldown`() {
        val dac = device(1, "DAC")
        connect(dac)
        val permissions = UsbPermissionRequests({ "auto" }) { error("unexpected retry") }
        assertFalse(permissions.ensure(context, "test"))
        checkNotNull(context.listener).onReceive(context, result(requests().single(), dac))
        assertFalse(checkNotNull(permissions.lastEvent).granted)
        assertNull(context.listener)
        assertFalse(permissions.ensure(context, "duplicate"))
        assertEquals(1, requests().size)
    }

    @Test
    fun `an Android USB request failure unregisters and allows an immediate retry`() {
        val dac = device(1, "DAC")
        connect(dac)
        val permissions = UsbPermissionRequests({ "auto" }) { error("unexpected retry") }
        doThrow(IllegalStateException("service unavailable")).doNothing()
            .`when`(usb).requestPermission(any<UsbDevice>(), any())
        assertFalse(permissions.ensure(context, "first"))
        assertNull(context.listener)
        assertFalse(permissions.ensure(context, "retry"))
        assertEquals(2, requests().size)
        checkNotNull(context.listener).onReceive(context, result(requests().last(), dac))
        assertNull(context.listener)
    }

    @Test
    fun `an authorized device that was removed cannot trigger playback`() {
        val dac = device(1, "DAC")
        connect(dac)
        val permissions = UsbPermissionRequests({ "auto" }) { error("unexpected retry") }
        permissions.ensure(context, "test")
        val reply = result(requests().single(), dac)
        connect(device(2, "DAC"))
        `when`(usb.hasPermission(dac)).thenReturn(true)
        checkNotNull(context.listener).onReceive(context, reply)
        assertNull(permissions.lastEvent)
        assertNull(context.listener)
    }

    private fun requests(): List<PendingIntent> = mockingDetails(usb).invocations
        .filter { it.method.name == "requestPermission" }
        .map { it.arguments[1] as PendingIntent }

    private fun result(pending: PendingIntent, device: UsbDevice): Intent =
        Intent(shadowOf(pending).savedIntent)
            .putExtra(UsbManager.EXTRA_DEVICE, device)
            .putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, true)

    private fun connect(vararg devices: UsbDevice) {
        val connected = devices.associateByTo(linkedMapOf()) { it.deviceName }
        `when`(usb.deviceList).thenReturn(connected)
    }

    private fun outputs(vararg devices: AudioDeviceInfo) {
        `when`(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(*devices))
    }

    private fun device(id: Int, name: String, type: Int = UsbConstants.USB_CLASS_AUDIO): UsbDevice {
        val stream = mock(UsbInterface::class.java)
        `when`(stream.interfaceClass).thenReturn(type)
        `when`(stream.interfaceSubclass).thenReturn(2)
        return mock(UsbDevice::class.java).also {
            `when`(it.deviceId).thenReturn(id)
            `when`(it.deviceName).thenReturn("usb-$id")
            `when`(it.vendorId).thenReturn(7)
            `when`(it.productId).thenReturn(8)
            `when`(it.productName).thenReturn(name)
            `when`(it.interfaceCount).thenReturn(1)
            `when`(it.getInterface(0)).thenReturn(stream)
        }
    }

    private fun output(id: Int, name: String): AudioDeviceInfo = mock(AudioDeviceInfo::class.java).also {
        `when`(it.id).thenReturn(id)
        `when`(it.type).thenReturn(AudioDeviceInfo.TYPE_USB_DEVICE)
        `when`(it.isSink).thenReturn(true)
        `when`(it.address).thenReturn("card=$id")
        `when`(it.productName).thenReturn(name)
        `when`(it.sampleRates).thenReturn(intArrayOf(44_100))
        `when`(it.channelCounts).thenReturn(intArrayOf(2))
        `when`(it.encodings).thenReturn(intArrayOf(2))
    }
}
