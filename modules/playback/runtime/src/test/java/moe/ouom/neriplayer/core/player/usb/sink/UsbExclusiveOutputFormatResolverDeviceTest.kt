package moe.ouom.neriplayer.core.player.usb.sink

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.usb.device.uac2PlaybackDescriptors
import moe.ouom.neriplayer.core.player.usb.session.PlayerPcmOpenRequest
import moe.ouom.neriplayer.core.player.usb.session.UsbSessionDevice
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class UsbExclusiveOutputFormatResolverDeviceTest {
    private val headsetDescription = "rate=44100 channels=2 bits=16 subslot=2 " +
        "rateMode=follow_source bitMode=auto policy=closest_supported"

    @Test
    fun `resolution fails without an audio manager or usb sink`() {
        val noAudioManager = mock(Context::class.java)
        val bluetoothOnly = contextWith(
            output(id = 1, type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, productName = "Buds"),
            output(id = 2, type = AudioDeviceInfo.TYPE_USB_DEVICE, productName = "Mic", isSink = false)
        )

        assertEquals("audio_manager_unavailable", resolve(noAudioManager).error)
        assertEquals("no_selected_system_usb_audio_output", resolve(bluetoothOnly).error)
    }

    @Test
    fun `matching names on two USB device ports do not authorize choosing the first`() {
        for (name in listOf("DAC", "", null)) {
            val system = contextWith(
                output(1, AudioDeviceInfo.TYPE_USB_DEVICE, name),
                output(2, AudioDeviceInfo.TYPE_USB_DEVICE, name, sampleRates = intArrayOf(96_000))
            )
            assertEquals("ambiguous_multiple_system_usb_audio_outputs", resolve(system, "auto").error)
            if (name == "DAC") {
                assertEquals("ambiguous_multiple_system_usb_audio_outputs", resolve(system, "usb:1:2:dac").error)
            }
        }
    }

    @Test
    fun `different USB addresses keep matching labels on different port types separate`() {
        val dac = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC")
        val headset = output(2, AudioDeviceInfo.TYPE_USB_HEADSET, "DAC")
        `when`(dac.address).thenReturn("card=1;device=0")
        `when`(headset.address).thenReturn("card=2;device=0")
        assertEquals("ambiguous_multiple_system_usb_audio_outputs", resolve(contextWith(dac, headset)).error)
        `when`(headset.address).thenReturn("card=1;device=0")
        assertEquals(2, resolve(contextWith(dac, headset)).format?.channelCount)
        assertEquals("no_selected_system_usb_audio_output", resolve(contextWith(dac), "usb:x:y:dac").error)
    }

    @Test
    fun `non Latin system outputs remain distinct and exact matching picks the requested DAC`() {
        val system = contextWith(
            output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "耳机甲"),
            output(2, AudioDeviceInfo.TYPE_USB_HEADSET, "耳机乙", sampleRates = intArrayOf(96_000))
        )
        assertEquals("ambiguous_multiple_system_usb_audio_outputs", resolve(system).error)
        assertEquals(listOf(96_000), resolve(system, "usb:1:2:耳机乙").format?.alternativeSampleRates)
    }

    @Test
    fun `a different named system DAC cannot supply capabilities for an opened host`() {
        val system = contextWith(output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "Other DAC"))
        assertEquals("no_selected_system_usb_audio_output", resolve(system, "usb:1:2:dac").error)
    }

    @Test
    fun truncatedUtf8ProductMatchesTheOpenedDacWithoutLosingItsFullKey() {
        val context = routingDisabledContext()
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val product = "耳机".repeat(6)
        `when`(usb.deviceList.values.single().productName).thenReturn(product)
        val port = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, product.take(10))
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(port))
        val key = "usb:4660:22136:$product"
        assertEquals(key, resolve(context, key).device?.key)
        assertEquals(key, resolve(context).device?.key)
    }

    @Test
    fun systemCapabilitiesStayWithThePermittedUsbHostUntilOpen() {
        val context = routingDisabledContext()
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val audio = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC One")
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(audio))
        val resolution = resolve(context)
        val expected = UsbSessionDevice(0, "/dev/bus/usb/001/002", "usb:4660:22136:dac_one")
        assertEquals(expected, resolution.device)
        fun request(value: UsbOutputFormatResolution) = PlayerPcmOpenRequest.create(
            context, 44_100, 2, C.ENCODING_PCM_16BIT, "PCM", value
        )
        assertNull(request(resolution.copy(format = null)))
        assertNull(request(resolution.copy(device = null)))
        val bound = checkNotNull(request(resolution))
        assertEquals(expected, bound.device)
        assertEquals("active_gate", bound.freshOpenReason(null, "active_gate"))
        assertNull(bound.freshOpenReason(expected, null))
        assertEquals("usb_device_changed", bound.freshOpenReason(expected.copy(id = 2), null))
    }

    @Test
    fun `a prefixed system port supplies capabilities for automatic and explicit selections`() {
        val context = routingDisabledContext()
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val port = output(1, AudioDeviceInfo.TYPE_USB_HEADSET, "USB-Audio - DAC One", sampleRates = intArrayOf(96_000))
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(port))
        val key = "usb:4660:22136:dac_one"
        for (resolution in listOf(resolve(context), resolve(context, key))) {
            assertNull(resolution.error)
            assertEquals(key, resolution.device?.key)
            assertEquals(listOf(96_000), resolution.format?.alternativeSampleRates)
        }
    }

    @Test
    fun resolverRejectsAUniqueLabelContradictedByTheOtherHost() {
        val context = routingDisabledContext()
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val first = usb.deviceList.values.single()
        val other = mock(UsbDevice::class.java)
        `when`(other.deviceName).thenReturn("other")
        `when`(other.productName).thenReturn("DAC Two")
        `when`(other.interfaceCount).thenReturn(1)
        val streaming = first.getInterface(0)
        `when`(other.getInterface(0)).thenReturn(streaming)
        `when`(usb.deviceList).thenReturn(hashMapOf("a" to first, "b" to other))
        val unrelated = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "Unknown")
        val borrowed = output(2, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC One", sampleRates = intArrayOf(96_000))
        `when`(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(unrelated, borrowed))
        assertEquals("no_selected_system_usb_audio_output", resolve(context, "usb:4660:22136:dac_one").error)
    }

    @Test
    fun `a nameless port requires a unique known host and a complete scan`() {
        val context = routingDisabledContext()
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val unknown = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, null)
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(unknown))
        val key = "usb:4660:22136:dac_one"
        assertEquals(2, resolve(context, key).format?.channelCount)
        assertEquals(2, resolve(context, "usb:04660:022136:dac_one").format?.channelCount)
        assertEquals("no_selected_system_usb_audio_output", resolve(context, "usb:7:8:other").error)
        val same = usb.deviceList.values.single()
        `when`(usb.deviceList).thenReturn(hashMapOf("a" to same, "b" to same))
        assertEquals("no_selected_system_usb_audio_output", resolve(context, key).error)
        `when`(usb.deviceList).thenThrow(SecurityException("detached"))
        assertEquals("usb_manager_unavailable", resolve(context, key).error)
    }

    @Test
    fun `a failed system query does not count as a disabled USB route`() {
        val context = routingDisabledContext()
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        `when`(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenThrow(IllegalStateException("offline"))
        assertEquals("audio_manager_unavailable", resolve(context).error)
    }

    @Test
    fun `capability failure keeps another output from becoming a replacement`() {
        val first = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC")
        val second = output(2, AudioDeviceInfo.TYPE_USB_HEADSET, "Headset")
        `when`(first.channelCounts).thenThrow(IllegalStateException("detached"))
        val system = contextWith(first, second)
        assertEquals("audio_manager_unavailable", resolve(system, "usb:1:2:dac").error)
        assertEquals(2, resolve(system, "usb:1:2:headset").format?.channelCount)
    }

    @Test
    fun `an unreadable output label prevents an ambiguous choice`() {
        val first = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC")
        val second = output(2, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC")
        `when`(first.productName).thenThrow(SecurityException("revoked"))
        assertEquals("audio_manager_unavailable", resolve(contextWith(first, second)).error)
    }

    @Test
    fun `a permitted dac without a system usb route resolves from standard rates`() {
        val context = routingDisabledContext()

        val resolved = resolve(context).format!!

        assertEquals(headsetDescription, resolved.description)
        assertEquals(2, resolved.channelCount)
        assertEquals(
            listOf(88_200, 176_400, 352_800, 48_000, 96_000, 192_000, 384_000),
            resolved.alternativeSampleRates
        )
        assertEquals(
            "no_selected_system_usb_audio_output",
            resolve(context, "usb:4660:22136:other_dac").error
        )
    }

    @Test
    fun `a dac that reports no sample rates is tried with the usual ones`() {
        val silent = output(1, AudioDeviceInfo.TYPE_USB_DEVICE, "DAC", sampleRates = intArrayOf())

        assertEquals(
            listOf(88_200, 176_400, 352_800, 48_000, 96_000, 192_000, 384_000),
            resolve(contextWith(silent)).format?.alternativeSampleRates
        )
    }

    @Test
    fun `a mono source on a dac without reported channels tries stereo before mono`() {
        val resolved = resolve(routingDisabledContext(), inputChannelCount = 1).format!!

        assertEquals(2, resolved.channelCount)
        assertEquals(listOf(1), resolved.alternativeChannelCounts)
        val candidates = UsbExclusiveOutputFormatResolver.openCandidates(resolved)
        assertEquals("a stereo-only DAC opens first, a mono-only DAC right after",
            listOf(2 to 44_100, 1 to 44_100), candidates.take(2).map { it.channelCount to it.sampleRate })
        assertEquals(candidates.size, candidates.map { it.description }.distinct().size)
    }

    @Test
    fun `a stereo source opens a dac whose descriptors only offer four channels`() {
        val fourChannelOnly = routingDisabledContext(uac2PlaybackDescriptors(4))

        val resolved = resolve(fourChannelOnly).format!!

        assertEquals(4, resolved.channelCount)
        assertEquals(emptyList<Int>(), resolved.alternativeChannelCounts)
        assertEquals(setOf(4), UsbExclusiveOutputFormatResolver.openCandidates(resolved).map { it.channelCount }.toSet())
    }

    @Test
    fun `descriptor channel counts replace the stereo then mono guess`() {
        val stereoOnly = routingDisabledContext(uac2PlaybackDescriptors(2))

        val resolved = resolve(stereoOnly, inputChannelCount = 1).format!!

        assertEquals(2, resolved.channelCount)
        assertEquals(emptyList<Int>(), resolved.alternativeChannelCounts)
    }

    @Test
    fun `descriptor channel counts keep the other layouts as fallbacks`() {
        // 单声道 44.1 kHz 加立体声 48 kHz 的声卡：立体声在源采样率下打不开，还得能退到单声道
        val monoAndStereo = routingDisabledContext(uac2PlaybackDescriptors(1, 2))

        val resolved = resolve(monoAndStereo, inputChannelCount = 1).format!!

        assertEquals(2, resolved.channelCount)
        assertEquals(listOf(1), resolved.alternativeChannelCounts)
        assertEquals(listOf(2 to 44_100, 1 to 44_100),
            UsbExclusiveOutputFormatResolver.openCandidates(resolved).take(2).map { it.channelCount to it.sampleRate })

        val stereoAndFour = resolve(routingDisabledContext(uac2PlaybackDescriptors(4, 2))).format!!
        assertEquals(2, stereoAndFour.channelCount)
        assertEquals(listOf(4), stereoAndFour.alternativeChannelCounts)
    }

    @Test
    fun `reported channel counts keep a single channel candidate`() {
        val reported = contextWith(output(id = 7, type = AudioDeviceInfo.TYPE_USB_DEVICE, productName = "DAC"))

        val resolved = resolve(reported, inputChannelCount = 1).format!!

        assertEquals(2, resolved.channelCount)
        assertEquals(emptyList<Int>(), resolved.alternativeChannelCounts)
        assertEquals(setOf(2), UsbExclusiveOutputFormatResolver.openCandidates(resolved).map { it.channelCount }.toSet())
    }

    @Test
    fun `explicit device keys select the exactly matching usb output`() {
        val context = contextWith(
            output(id = 1, type = AudioDeviceInfo.TYPE_USB_DEVICE, productName = "FiiO K7", sampleRates = intArrayOf(96_000)),
            output(id = 2, type = AudioDeviceInfo.TYPE_USB_HEADSET, productName = "USB Headset", sampleRates = intArrayOf(48_000)),
            output(id = 3, type = AudioDeviceInfo.TYPE_USB_ACCESSORY, productName = "FiiO K7", sampleRates = intArrayOf(192_000)),
            output(id = 4, type = AudioDeviceInfo.TYPE_USB_DEVICE, productName = null, sampleRates = intArrayOf(32_000))
        )

        val headset = resolve(context, "usb:1:2:usb_headset").format!!
        val dac = resolve(context, "usb:9:9:fiio_k7").format!!

        assertEquals(headsetDescription, headset.description)
        assertEquals(listOf(48_000), headset.alternativeSampleRates)
        assertEquals(listOf(96_000), dac.alternativeSampleRates)
        assertEquals("ambiguous_multiple_system_usb_audio_outputs", resolve(context, "auto").error)
        assertEquals("ambiguous_multiple_system_usb_audio_outputs", resolve(context, "  ").error)
        listOf("usb:1:2:missing", "usb:1:2", "hid:1:2:fiio_k7", "usb:1:2: ").forEach { key ->
            assertEquals(key, "no_selected_system_usb_audio_output", resolve(context, key).error)
        }
    }

    @Test
    fun `pcm encodings map to source bit depth and sample width`() {
        val expected = mapOf(
            C.ENCODING_PCM_8BIT to (8 to 1),
            C.ENCODING_PCM_16BIT to (16 to 2),
            C.ENCODING_PCM_16BIT_BIG_ENDIAN to (16 to 2),
            C.ENCODING_PCM_24BIT to (24 to 3),
            C.ENCODING_PCM_24BIT_BIG_ENDIAN to (24 to 3),
            C.ENCODING_PCM_32BIT to (32 to 4),
            C.ENCODING_PCM_32BIT_BIG_ENDIAN to (32 to 4),
            C.ENCODING_PCM_FLOAT to (32 to 4)
        )

        expected.forEach { (encoding, depthAndWidth) ->
            assertEquals(
                "encoding=$encoding",
                depthAndWidth,
                UsbExclusiveOutputFormatResolver.sourceBitDepthForEncoding(encoding) to
                    UsbExclusiveOutputFormatResolver.pcmBytesPerSampleForEncoding(encoding)
            )
        }
        assertNull(UsbExclusiveOutputFormatResolver.sourceBitDepthForEncoding(C.ENCODING_INVALID))
        assertNull(UsbExclusiveOutputFormatResolver.pcmBytesPerSampleForEncoding(C.ENCODING_INVALID))
    }

    @Test
    fun `compatible sample rates prefer the source rate family`() {
        assertEquals(
            listOf(44_100, 88_200, 48_000, 32_000),
            UsbExclusiveOutputFormatResolver.nativeSampleRateCandidates(
                preferences = UsbExclusivePreferences(),
                inputSampleRate = 44_100,
                reportedSampleRates = listOf(32_000, 48_000, 0, 88_200)
            )
        )
    }

    @Test
    fun `output descriptions need every numeric field`() {
        val valid = "rate=96000 channels=2 bits=24 subslot=4 rateMode=auto"
        val parsed = UsbExclusiveOutputFormatResolver.outputFormatFromDescription(valid, bufferDurationMs = 250)!!

        assertEquals(ResolvedUsbOutputFormat(96_000, 2, 24, 4, 250, valid), parsed)
        listOf(
            "channels=2 bits=24 subslot=4",
            "rate=fast channels=2 bits=24 subslot=4",
            "rate=96000 bits=24 subslot=4",
            "rate=96000 channels=two bits=24 subslot=4",
            "rate=96000 channels=2 subslot=4",
            "rate=96000 channels=2 bits=deep subslot=4",
            "rate=96000 channels=2 bits=24",
            "rate=96000 channels=2 bits=24 subslot=wide"
        ).forEach { description ->
            assertNull(description, UsbExclusiveOutputFormatResolver.outputFormatFromDescription(description, 250))
        }
    }

    @Test
    fun `equivalent outputs must agree on every native format field`() {
        val current = "rate=96000 channels=2 bits=24 subslot=4 rateMode=follow_source"

        assertTrue(UsbExclusiveOutputFormatResolver.canReuseEquivalentOutput(current, current))
        assertTrue(
            UsbExclusiveOutputFormatResolver.canReuseEquivalentOutput(
                current,
                "rate=96000 channels=2 bits=24 subslot=4 rateMode=96000"
            )
        )
        listOf(
            "rate=48000 channels=2 bits=24 subslot=4",
            "rate=96000 channels=1 bits=24 subslot=4",
            "rate=96000 channels=2 bits=32 subslot=4",
            "rate=96000 channels=2 bits=24 subslot=3",
            "garbage"
        ).forEach { preferred ->
            assertFalse(preferred, UsbExclusiveOutputFormatResolver.canReuseEquivalentOutput(current, preferred))
        }
        assertFalse(UsbExclusiveOutputFormatResolver.canReuseEquivalentOutput("garbage", current))
    }

    private fun resolve(
        context: Context,
        deviceKey: String? = null,
        inputChannelCount: Int = 2
    ) = UsbExclusiveOutputFormatResolver.resolve(
        context = context,
        inputSampleRate = 44_100,
        inputChannelCount = inputChannelCount,
        inputEncoding = C.ENCODING_PCM_16BIT,
        resolvedDeviceKey = deviceKey
    )

    private fun routingDisabledContext(rawDescriptors: ByteArray? = null): Context {
        val speaker = output(id = 2, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, productName = "Speaker")
        val audioManager = mock(AudioManager::class.java)
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(speaker))
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_ALL)).thenReturn(arrayOf(speaker))
        val endpoint = mock(UsbEndpoint::class.java).also {
            `when`(it.direction).thenReturn(UsbConstants.USB_DIR_OUT)
            `when`(it.type).thenReturn(UsbConstants.USB_ENDPOINT_XFER_ISOC)
            `when`(it.address).thenReturn(0x01)
            `when`(it.attributes).thenReturn(UsbConstants.USB_ENDPOINT_XFER_ISOC)
        }
        val streaming = mock(UsbInterface::class.java).also {
            `when`(it.interfaceClass).thenReturn(UsbConstants.USB_CLASS_AUDIO)
            `when`(it.interfaceSubclass).thenReturn(0x02)
            `when`(it.endpointCount).thenReturn(1)
            `when`(it.getEndpoint(0)).thenReturn(endpoint)
        }
        val dac = mock(UsbDevice::class.java).also {
            `when`(it.deviceName).thenReturn("/dev/bus/usb/001/002")
            `when`(it.productName).thenReturn("DAC One")
            `when`(it.vendorId).thenReturn(0x1234)
            `when`(it.productId).thenReturn(0x5678)
            `when`(it.interfaceCount).thenReturn(1)
            `when`(it.getInterface(0)).thenReturn(streaming)
        }
        val usbManager = mock(UsbManager::class.java)
        `when`(usbManager.deviceList).thenReturn(hashMapOf("/dev/bus/usb/001/002" to dac))
        `when`(usbManager.hasPermission(dac)).thenReturn(true)
        if (rawDescriptors != null) {
            val connection = mock(UsbDeviceConnection::class.java)
            `when`(connection.rawDescriptors).thenReturn(rawDescriptors)
            `when`(usbManager.openDevice(dac)).thenReturn(connection)
        }
        return mock(Context::class.java).also {
            `when`(it.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audioManager)
            `when`(it.getSystemService(Context.USB_SERVICE)).thenReturn(usbManager)
        }
    }

    private fun contextWith(vararg outputs: AudioDeviceInfo): Context {
        val audioManager = mock(AudioManager::class.java)
        `when`(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(arrayOf(*outputs))
        return mock(Context::class.java).also {
            `when`(it.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audioManager)
        }
    }

    private fun output(
        id: Int,
        type: Int,
        productName: String?,
        isSink: Boolean = true,
        sampleRates: IntArray = intArrayOf(44_100)
    ): AudioDeviceInfo = mock(AudioDeviceInfo::class.java).also {
        `when`(it.id).thenReturn(id)
        `when`(it.type).thenReturn(type)
        `when`(it.isSink).thenReturn(isSink)
        `when`(it.productName).thenReturn(productName)
        `when`(it.sampleRates).thenReturn(sampleRates)
        `when`(it.channelCounts).thenReturn(intArrayOf(2))
    }
}
