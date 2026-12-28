package moe.ouom.neriplayer.core.player.usb.device

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import moe.ouom.neriplayer.core.player.debug.UsbPermissionRequests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class UsbExclusivePermittedDeviceAccessTest {

    private val usbManager = mock(UsbManager::class.java)
    private val connection = mock(UsbDeviceConnection::class.java)

    @Test
    fun `missing or foreign usb service opens nothing`() {
        assertNull(openPermittedUsbAudioDevice(context(usbService = null)))
        assertNull(openPermittedUsbAudioDevice(context(usbService = Any())))
    }

    @Test
    fun `auto selection opens the only permitted dac with a streaming interface`() {
        val dac = usbDevice("/dev/bus/usb/001/004", "DAC One", streamingInterface())
        val locked = usbDevice("/dev/bus/usb/001/002", "Locked DAC", streamingInterface())
        val revoked = usbDevice("/dev/bus/usb/001/003", "Revoked DAC", streamingInterface())
        val controlOnly = usbDevice(
            "/dev/bus/usb/001/005",
            "Headset Buttons",
            usbInterface(UsbConstants.USB_CLASS_AUDIO, subclass = 0x01),
            usbInterface(UsbConstants.USB_CLASS_HID, subclass = 0x00)
        )
        val keyboard = usbDevice("/dev/bus/usb/001/006", "Keyboard", usbInterface(UsbConstants.USB_CLASS_HID, 0x02))
        attach(dac, locked, revoked, controlOnly, keyboard)
        grant(dac, controlOnly, keyboard)
        `when`(usbManager.hasPermission(revoked)).thenThrow(SecurityException("revoked"))
        `when`(usbManager.openDevice(dac)).thenReturn(connection)

        val opened = openPermittedUsbAudioDevice(context(usbManager))

        assertSame(dac, opened?.first)
        assertSame(connection, opened?.second)
    }

    @Test
    fun `auto selection refuses to guess between two permitted dacs`() {
        val first = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface())
        val second = usbDevice("/dev/bus/usb/001/003", "DAC Two", streamingInterface())
        attach(first, second)
        grant(first, second)

        assertNull(openPermittedUsbAudioDevice(context(usbManager)))
        verify(usbManager, never()).openDevice(any())
    }

    @Test
    fun `explicit key opens the matching dac and never substitutes another`() {
        val first = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface())
        val second = usbDevice("/dev/bus/usb/001/003", "DAC Two", streamingInterface())
        attach(first, second)
        grant(first, second)
        `when`(usbManager.openDevice(second)).thenReturn(connection)

        val opened = openPermittedUsbAudioDevice(context(usbManager), "usb:4660:22136:dac_two")
        val absent = openPermittedUsbAudioDevice(context(usbManager), "usb:4660:22136:dac_three")

        assertSame(second, opened?.first)
        assertSame(connection, opened?.second)
        assertNull(absent)
        verify(usbManager, never()).openDevice(first)
    }

    @Test
    fun `saved unnamed DAC keys require a unique host even before permission is granted`() {
        val old = "usb:4660:22136:dev_bus_usb_001_002"
        val first = usbDevice("/dev/bus/usb/001/002", null, streamingInterface())
        val replugged = usbDevice("/dev/bus/usb/001/003", null, streamingInterface())
        val keys = listOf(old, first.usbExclusiveDeviceKey())
        val port = audioOutput(4, AudioDeviceInfo.TYPE_USB_DEVICE, "USB-Audio - USB Device 0x1234:0x5678")
        val context = context(usbManager, audioManager(port))
        val permissions = UsbPermissionRequests({ old }) { error("unexpected retry") }
        attach(first, replugged)
        assertFalse(permissions.ensure(context, "ambiguous"))
        verify(usbManager, never()).requestPermission(any<UsbDevice>(), any())
        attach(replugged)
        for (key in keys) {
            assertTrue(replugged.matchesUsbExclusiveDeviceKey(key))
            assertNull(openPermittedUsbAudioDevice(context, key))
        }
        grant(replugged)
        assertTrue(permissions.ensure(context, "reconnected"))
        `when`(usbManager.openDevice(replugged)).thenReturn(connection)
        for (key in keys) {
            assertSame(replugged, openPermittedUsbAudioDevice(context, key)?.first)
            assertSame(port, systemUsbAudioOutput(context, key))
        }
        attach(first, replugged)
        for (key in keys) {
            assertEquals(UsbExclusiveDeviceSelectionOutcome.AMBIGUOUS, selectPermittedUsbAudioDevice(usbManager, key).outcome)
            assertNull(openPermittedUsbAudioDevice(context, key))
        }
        grant(first)
        for (key in keys) assertNull(openPermittedUsbAudioDevice(context, key))
        `when`(first.productName).thenReturn("Named")
        for (key in keys) assertNull(openPermittedUsbAudioDevice(context, key))
        assertSame(first, selectPermittedUsbAudioDevice(usbManager, "usb:4660:22136:named").device)
        verify(usbManager, never()).openDevice(first)
        verify(usbManager, org.mockito.Mockito.times(2)).openDevice(replugged)
    }

    @Test
    fun `permission revoked between selection and open never falls back to another DAC`() {
        val first = usbDevice("one", "DAC One", streamingInterface())
        val second = usbDevice("two", "DAC Two", streamingInterface())
        attach(first, second)
        grant(first, second)
        `when`(usbManager.openDevice(second)).thenThrow(SecurityException("permission revoked"))
        assertNull(openPermittedUsbAudioDevice(context(usbManager), "usb:4660:22136:dac_two"))
        verify(usbManager).openDevice(second)
        verify(usbManager, never()).openDevice(first)
    }

    @Test
    fun `a descriptor lost during matching does not make another device unique`() {
        val first = usbDevice("one", "DAC", streamingInterface())
        val second = usbDevice("two", "DAC", streamingInterface())
        attach(first, second)
        grant(first, second)
        `when`(first.productName).thenThrow(SecurityException("detached"))
        assertNull(openPermittedUsbAudioDevice(context(usbManager), "usb:4660:22136:dac"))
        verify(usbManager, never()).openDevice(any())
    }

    @Test
    fun `USB service loss between scans leaves the device closed`() {
        val unavailable = context(usbManager)
        `when`(unavailable.getSystemService(Context.USB_SERVICE)).thenThrow(IllegalStateException("unavailable"))
        assertNull(openPermittedUsbAudioDevice(unavailable))
        assertEquals(emptyList<Int>(), permittedUsbAudioOutputChannelCounts(unavailable))
        assertFalse(hasPermittedUsbAudioOutput(unavailable))
        assertFalse(hasNoUsbAudioDevice(unavailable))
    }

    @Test
    fun `refused connections and failing device queries open nothing`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface())
        attach(dac)
        grant(dac)

        assertNull(openPermittedUsbAudioDevice(context(usbManager)))
        verify(usbManager).openDevice(dac)

        `when`(usbManager.deviceList).thenThrow(IllegalStateException("usb service died"))
        assertNull(openPermittedUsbAudioDevice(context(usbManager)))
    }

    @Test
    fun `only a confirmed absence of both USB hosts and outputs allows mixed system audio`() {
        attach()
        val audioManager = audioManager(audioOutput(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"))
        val context = context(usbManager, audioManager)
        assertTrue(hasNoUsbAudioDevice(context))

        attach(usbDevice("/dev/bus/usb/001/002", "Locked DAC", streamingInterface()))
        assertFalse(hasNoUsbAudioDevice(context))

        attach()
        val output = audioOutput(4, AudioDeviceInfo.TYPE_USB_HEADSET, "USB headset")
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(output))
        assertFalse(hasNoUsbAudioDevice(context))
    }

    @Test
    fun `a missing USB service only confirms absence on devices without USB host support`() {
        val context = context(usbService = null, audioService = audioManager())
        val packages = mock(PackageManager::class.java)
        `when`(context.packageManager).thenReturn(packages)
        `when`(packages.hasSystemFeature(PackageManager.FEATURE_USB_HOST)).thenReturn(true)
        assertFalse(hasNoUsbAudioDevice(context))
        `when`(packages.hasSystemFeature(PackageManager.FEATURE_USB_HOST)).thenReturn(false)
        assertTrue(hasNoUsbAudioDevice(context))
    }

    @Test
    fun `failed device queries do not authorize mixed system output`() {
        val audioManager = audioManager()
        val context = context(usbManager, audioManager)
        `when`(usbManager.deviceList).thenThrow(IllegalStateException("usb service died"))
        assertFalse(hasNoUsbAudioDevice(context))
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            .thenThrow(IllegalStateException("audio server died"))
        assertFalse(hasNoUsbAudioDevice(context))
    }

    @Test
    fun `permitted host with one usb dac sink reports an exclusive output`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface())
        attach(dac)
        grant(dac)
        val audioManager = audioManager(
            audioOutput(id = 12, type = AudioDeviceInfo.TYPE_USB_HEADSET, name = "DAC One"),
            audioOutput(id = 4, type = AudioDeviceInfo.TYPE_USB_DEVICE, name = "DAC One"),
            audioOutput(id = 2, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, name = "Speaker"),
            audioOutput(id = 5, type = AudioDeviceInfo.TYPE_USB_ACCESSORY, name = "Mic", sink = false)
        )

        assertTrue(hasPermittedUsbAudioOutput(context(usbManager, audioManager)))
    }

    @Test
    fun `a single permitted host cannot disambiguate two system DAC ports with the same name`() {
        val dac = usbDevice("one", "DAC", streamingInterface())
        attach(dac)
        grant(dac)
        val audioManager = audioManager(
            audioOutput(1, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC"),
            audioOutput(2, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC")
        )
        val context = context(usbManager, audioManager)
        assertFalse(hasPermittedUsbAudioOutput(context))
        assertFalse(hasPermittedUsbAudioOutput(context, "usb:4660:22136:dac"))
    }

    @Test
    fun `system ports must belong to the permitted DAC even when it is the only granted device`() {
        val dac = usbDevice("one", "DAC One", streamingInterface())
        grant(dac)
        for (other in listOf("DAC Two", "DAC One", "")) {
            attach(usbDevice("two", other, streamingInterface()), dac)
            val audio = audioManager(audioOutput(1, AudioDeviceInfo.TYPE_USB_DEVICE, other))
            val context = context(usbManager, audio)
            assertFalse(hasPermittedUsbAudioOutput(context))
            assertFalse(hasPermittedUsbAudioOutput(context, "usb:4660:22136:dac_one"))
        }
        attach(usbDevice("two", "DAC Two", streamingInterface()), dac)
        val audio = audioManager(audioOutput(2, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC One"))
        assertTrue(hasPermittedUsbAudioOutput(context(usbManager, audio)))
    }

    @Test
    fun onlyTheAlsaShortNameOfTheLongProductIsAcceptedForAnExplicitSelection() {
        val product = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 DAC"
        val dac = usbDevice("one", product, streamingInterface())
        attach(dac)
        grant(dac)
        val key = dac.usbExclusiveDeviceKey()
        fun usable(label: String, selection: String = key): Boolean {
            val port = audioOutput(1, AudioDeviceInfo.TYPE_USB_DEVICE, label)
            return hasPermittedUsbAudioOutput(context(usbManager, audioManager(port)), selection)
        }
        assertTrue(usable(product.take(31)))
        assertTrue(usable(product.take(31), "auto"))
        assertFalse(usable(product.take(30)))
        assertFalse(usable(product.take(30) + "z"))
        assertFalse(usable("Other DAC"))
        val twin = usbDevice("two", product.take(31) + " other", streamingInterface())
        attach(twin, dac)
        assertFalse(usable(product.take(31)))
    }

    @Test
    fun `the system port name keeps the ALSA driver prefix that the USB product name lacks`() {
        // 真机上 CS43131 和 AB13X 的系统端口名都带驱动名前缀
        for (product in listOf("CS43131 HIFI Audio", "AB13X USB Audio", "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 DAC")) {
            val dac = usbDevice("one", product, streamingInterface())
            attach(dac)
            grant(dac)
            val port = audioOutput(1, AudioDeviceInfo.TYPE_USB_HEADSET, "USB-Audio - ${product.take(31)}")
            val context = context(usbManager, audioManager(port))
            assertTrue(product, hasPermittedUsbAudioOutput(context))
            assertTrue(product, hasPermittedUsbAudioOutput(context, dac.usbExclusiveDeviceKey()))
        }
    }

    @Test
    fun `prefixed port names still identify one of two connected DACs`() {
        val active = usbDevice("one", "DAC One", streamingInterface())
        val other = usbDevice("two", "DAC Two", streamingInterface())
        attach(active, other)
        grant(active)
        val own = audioOutput(1, AudioDeviceInfo.TYPE_USB_HEADSET, "USB-Audio - DAC One")
        val foreign = audioOutput(2, AudioDeviceInfo.TYPE_USB_HEADSET, "USB-Audio - DAC Two")
        val key = active.usbExclusiveDeviceKey()
        assertTrue(hasPermittedUsbAudioOutput(context(usbManager, audioManager(own, foreign)), key))
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, audioManager(foreign)), key))
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, audioManager(foreign))))
    }

    @Test
    fun `a DAC without a product name matches the id name given by the kernel`() {
        val dac = usbDevice("/dev/bus/usb/001/002", null, streamingInterface())
        attach(dac)
        grant(dac)
        fun usable(label: String): Boolean {
            val port = audioOutput(1, AudioDeviceInfo.TYPE_USB_HEADSET, label)
            return hasPermittedUsbAudioOutput(context(usbManager, audioManager(port)))
        }
        assertTrue(usable("USB-Audio - USB Device 0x1234:0x5678"))
        assertTrue("an empty short name leaves an unnamed port", usable("USB-Audio - "))
        assertFalse(usable("USB-Audio - USB Device 0x1234:0x5679"))
    }

    @Test
    fun oneMatchingLabelDoesNotProveOwnershipWhenTheOtherDacIsMislabelled() {
        val active = usbDevice("one", "耳机甲", streamingInterface())
        val other = usbDevice("two", "耳机乙", streamingInterface())
        attach(active, other)
        grant(active)
        val key = "usb:4660:22136:耳机甲"
        val misleading = audioManager(
            audioOutput(1, AudioDeviceInfo.TYPE_USB_DEVICE, "System DAC"),
            audioOutput(2, AudioDeviceInfo.TYPE_USB_DEVICE, "耳机甲")
        )
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, misleading), key))
        val consistent = audioManager(
            audioOutput(1, AudioDeviceInfo.TYPE_USB_DEVICE, "耳机甲"),
            audioOutput(2, AudioDeviceInfo.TYPE_USB_DEVICE, "耳机乙")
        )
        assertTrue(hasPermittedUsbAudioOutput(context(usbManager, consistent), key))
    }

    @Test
    fun `sinks of two different dacs need an explicit key`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface())
        attach(dac)
        grant(dac)
        val audioManager = audioManager(
            audioOutput(id = 4, type = AudioDeviceInfo.TYPE_USB_DEVICE, name = "DAC One"),
            audioOutput(id = 6, type = AudioDeviceInfo.TYPE_USB_ACCESSORY, name = "Dock DAC")
        )
        val context = context(usbManager, audioManager)

        assertFalse(hasPermittedUsbAudioOutput(context))
        assertTrue(hasPermittedUsbAudioOutput(context, "usb:4660:22136:dac_one"))
    }

    @Test
    fun `the system can play on the chosen dac only when it lists that dac as an output`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface())
        attach(dac)
        grant(dac)
        fun usable(vararg outputs: AudioDeviceInfo) = systemUsbAudioOutput(context(usbManager, audioManager(*outputs)))
        val speaker = audioOutput(id = 2, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, name = "Speaker")
        val dacOutput = audioOutput(id = 4, type = AudioDeviceInfo.TYPE_USB_DEVICE, name = "DAC One")

        assertSame(dacOutput, usable(speaker, dacOutput))
        assertNull("only the phone speaker", usable(speaker))
        assertNull("another device", usable(audioOutput(id = 5, type = AudioDeviceInfo.TYPE_USB_HEADSET, name = "Dock DAC")))
        assertNull("a microphone", usable(audioOutput(id = 6, type = AudioDeviceInfo.TYPE_USB_DEVICE, name = "DAC One", sink = false)))

        val unreadable = audioManager()
        `when`(unreadable.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenThrow(IllegalStateException("audio server died"))
        assertNull("nothing can be read", systemUsbAudioOutput(context(usbManager, unreadable)))
    }

    @Test
    fun `missing permission audio service or output list reports no exclusive output`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface())
        attach(dac)
        val audioManager = audioManager(
            audioOutput(id = 4, type = AudioDeviceInfo.TYPE_USB_DEVICE, name = "DAC One")
        )
        val withoutPermission = context(usbManager, audioManager)

        assertFalse(hasPermittedUsbAudioOutput(withoutPermission))
        verify(withoutPermission, never()).getSystemService(Context.AUDIO_SERVICE)

        grant(dac)
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, audioService = null)))

        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            .thenThrow(IllegalStateException("audio server died"))
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, audioManager)))
    }

    @Test
    fun `a permitted dac the system never published counts when usb audio routing is disabled`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface(playbackEndpoint()))
        attach(dac)
        grant(dac)
        val speaker = audioOutput(id = 2, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, name = "Speaker")
        val microphone = audioOutput(id = 3, type = AudioDeviceInfo.TYPE_BUILTIN_MIC, name = "Mic", sink = false)
        val audioManager = audioManager(speaker)
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_ALL)).thenReturn(arrayOf(speaker, microphone))
        val context = context(usbManager, audioManager)

        assertTrue(isSystemUsbAudioRoutingAbsent(context))
        assertTrue(hasPermittedUsbAudioOutput(context))
        assertNull("the system itself cannot play on it", systemUsbAudioOutput(context))
        assertTrue(hasPermittedUsbAudioOutput(context, "usb:4660:22136:dac_one"))
        assertFalse(hasPermittedUsbAudioOutput(context, "usb:4660:22136:dac_two"))
    }

    @Test
    fun `a usb microphone without a playback endpoint is not mistaken for disabled routing`() {
        val microphone = usbDevice(
            "/dev/bus/usb/001/002",
            "USB Mic",
            streamingInterface(endpoint(UsbConstants.USB_DIR_IN, UsbConstants.USB_ENDPOINT_XFER_ISOC)),
            streamingInterface(endpoint(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_BULK))
        )
        attach(microphone)
        grant(microphone)
        val audioManager = audioManager()
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_ALL)).thenReturn(emptyArray())

        assertFalse(isSystemUsbAudioRoutingAbsent(context(usbManager, audioManager)))
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, audioManager)))
    }

    @Test
    fun `a capture interface with only a feedback OUT endpoint is not a playable output`() {
        val captureWithFeedback = usbDevice(
            "/dev/bus/usb/001/002",
            "USB Capture",
            streamingInterface(
                endpoint(UsbConstants.USB_DIR_IN, UsbConstants.USB_ENDPOINT_XFER_ISOC),
                endpoint(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_ISOC, usage = 0x10)
            )
        )
        attach(captureWithFeedback)
        grant(captureWithFeedback)
        val audioManager = audioManager()
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_ALL)).thenReturn(emptyArray())

        assertFalse(isSystemUsbAudioRoutingAbsent(context(usbManager, audioManager)))
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, audioManager)))
    }

    @Test
    fun `descriptor channel counts come from the permitted dac and release the probe connection`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface(playbackEndpoint()))
        attach(dac)
        val context = context(usbManager)
        assertEquals(emptyList<Int>(), permittedUsbAudioOutputChannelCounts(context))
        verify(usbManager, never()).openDevice(any())

        grant(dac)
        assertEquals("a refused connection reads nothing", emptyList<Int>(), permittedUsbAudioOutputChannelCounts(context))

        `when`(usbManager.openDevice(dac)).thenReturn(connection)
        `when`(connection.rawDescriptors).thenReturn(uac2PlaybackDescriptors(4))
        val other = usbDevice("/dev/bus/usb/001/003", "DAC One", streamingInterface(playbackEndpoint()))
        assertEquals(emptyList<Int>(), permittedUsbAudioOutputChannelCounts(context, expectedDevice = other))
        assertEquals(listOf(4), permittedUsbAudioOutputChannelCounts(context))
        verify(connection).close()

        `when`(connection.rawDescriptors).thenThrow(IllegalStateException("device gone"))
        assertEquals(emptyList<Int>(), permittedUsbAudioOutputChannelCounts(context))
        verify(connection, org.mockito.Mockito.times(2)).close()
    }

    @Test
    fun `any usb device the system published means routing is enabled`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface(playbackEndpoint()))
        attach(dac)
        grant(dac)
        val audioManager = audioManager()
        val usbSource = audioOutput(id = 7, type = AudioDeviceInfo.TYPE_USB_DEVICE, name = "DAC One", sink = false)
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_ALL)).thenReturn(arrayOf(usbSource))

        assertFalse(isSystemUsbAudioRoutingAbsent(context(usbManager, audioManager)))
        assertFalse(hasPermittedUsbAudioOutput(context(usbManager, audioManager)))
    }

    @Test
    fun `disabled routing needs a permitted dac and a readable device list`() {
        val dac = usbDevice("/dev/bus/usb/001/002", "DAC One", streamingInterface(playbackEndpoint()))
        attach(dac)
        val audioManager = audioManager()
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_ALL)).thenReturn(emptyArray())

        assertFalse(isSystemUsbAudioRoutingAbsent(context(usbManager, audioManager)))

        grant(dac)
        assertTrue(isSystemUsbAudioRoutingAbsent(context(usbManager, audioManager)))
        assertFalse(isSystemUsbAudioRoutingAbsent(context(usbManager, audioService = null)))
        assertFalse(isSystemUsbAudioRoutingAbsent(context(usbService = null, audioService = audioManager)))

        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_ALL))
            .thenThrow(IllegalStateException("audio server died"))
        assertFalse(isSystemUsbAudioRoutingAbsent(context(usbManager, audioManager)))
    }

    private fun context(usbService: Any?, audioService: Any? = null): Context =
        mock(Context::class.java).also {
            `when`(it.applicationContext).thenReturn(it)
            `when`(it.getSystemService(Context.USB_SERVICE)).thenReturn(usbService)
            `when`(it.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audioService)
        }

    private fun attach(vararg devices: UsbDevice) {
        val attached = HashMap<String, UsbDevice>().apply {
            devices.forEach { put(it.deviceName, it) }
        }
        `when`(usbManager.deviceList).thenReturn(attached)
    }

    private fun grant(vararg devices: UsbDevice) {
        devices.forEach { `when`(usbManager.hasPermission(it)).thenReturn(true) }
    }

    private fun streamingInterface(vararg endpoints: UsbEndpoint): UsbInterface =
        usbInterface(UsbConstants.USB_CLASS_AUDIO, subclass = 0x02, endpoints = endpoints)

    private fun usbInterface(
        interfaceClass: Int,
        subclass: Int,
        endpoints: Array<out UsbEndpoint> = emptyArray()
    ): UsbInterface =
        mock(UsbInterface::class.java).also {
            `when`(it.interfaceClass).thenReturn(interfaceClass)
            `when`(it.interfaceSubclass).thenReturn(subclass)
            `when`(it.endpointCount).thenReturn(endpoints.size)
            endpoints.forEachIndexed { index, endpoint -> `when`(it.getEndpoint(index)).thenReturn(endpoint) }
        }

    private fun playbackEndpoint(): UsbEndpoint =
        endpoint(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_ISOC)

    /** [usage] 是 bmAttributes 的用途位：0x00 数据，0x10 反馈，0x20 隐式反馈数据 */
    private fun endpoint(direction: Int, type: Int, usage: Int = 0x00): UsbEndpoint =
        mock(UsbEndpoint::class.java).also {
            `when`(it.direction).thenReturn(direction)
            `when`(it.type).thenReturn(type)
            `when`(it.address).thenReturn(direction or 0x01)
            `when`(it.attributes).thenReturn(type or usage)
        }

    private fun usbDevice(path: String, product: String?, vararg interfaces: UsbInterface): UsbDevice =
        mock(UsbDevice::class.java).also { device ->
            `when`(device.deviceName).thenReturn(path)
            `when`(device.productName).thenReturn(product)
            `when`(device.vendorId).thenReturn(0x1234)
            `when`(device.productId).thenReturn(0x5678)
            `when`(device.interfaceCount).thenReturn(interfaces.size)
            interfaces.forEachIndexed { index, usbInterface ->
                `when`(device.getInterface(index)).thenReturn(usbInterface)
            }
        }

    private fun audioManager(vararg outputs: AudioDeviceInfo): AudioManager =
        mock(AudioManager::class.java).also {
            `when`(it.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(*outputs))
        }

    private fun audioOutput(id: Int, type: Int, name: String, sink: Boolean = true): AudioDeviceInfo =
        mock(AudioDeviceInfo::class.java).also {
            `when`(it.id).thenReturn(id)
            `when`(it.type).thenReturn(type)
            `when`(it.productName).thenReturn(name)
            `when`(it.isSink).thenReturn(sink)
        }
}
