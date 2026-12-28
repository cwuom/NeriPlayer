package moe.ouom.neriplayer.core.player.usb.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioDescriptorChannelsTest {

    @Test
    fun `uac2 playback alternates report their channel counts in descriptor order`() {
        val raw = deviceDescriptor() +
            streamingAlternate(alternate = 0, protocol = UAC2) +
            streamingAlternate(alternate = 1, protocol = UAC2) + uac2General(4) + isoEndpoint(0x01, ASYNC_DATA) +
            streamingAlternate(alternate = 2, protocol = UAC2) + uac2General(2) + isoEndpoint(0x01, ASYNC_DATA) +
            streamingAlternate(alternate = 3, protocol = UAC2) + uac2General(4) + isoEndpoint(0x01, ASYNC_DATA)

        assertEquals(listOf(4, 2), usbAudioOutputChannelCounts(raw))
    }

    @Test
    fun `uac1 playback alternates read the type I format descriptor`() {
        val raw = deviceDescriptor() +
            streamingAlternate(alternate = 1, protocol = UAC1) + uac1General() + uac1FormatTypeI(1) +
            isoEndpoint(0x02, ADAPTIVE_DATA)

        assertEquals(listOf(1), usbAudioOutputChannelCounts(raw))

        // 采样率表为空的格式描述符只有 8 个字节
        val shortest = deviceDescriptor() + streamingAlternate(alternate = 1, protocol = UAC1) + uac1General() +
            bytes(8, 0x24, 0x02, 0x01, 2, 2, 16, 0) + isoEndpoint(0x02, ADAPTIVE_DATA)
        assertEquals(listOf(2), usbAudioOutputChannelCounts(shortest))
    }

    @Test
    fun `alternates native cannot open as type I pcm contribute nothing`() {
        val raw = deviceDescriptor() +
            streamingAlternate(alternate = 1, protocol = UAC1) + uac1General() + uac1FormatTypeI(4) +
            isoEndpoint(0x02, ADAPTIVE_DATA) +
            // IEEE_FLOAT 的二声道备用设置
            streamingAlternate(alternate = 2, protocol = UAC1) + uac1General(formatTag = 0x0003) +
            uac1FormatTypeI(2) + isoEndpoint(0x02, ADAPTIVE_DATA) +
            // 没有 AS_GENERAL，格式标签未知
            streamingAlternate(alternate = 3, protocol = UAC1) + uac1FormatTypeI(6) +
            isoEndpoint(0x02, ADAPTIVE_DATA) +
            // UAC2：只有浮点位、以及不是 Type I 的备用设置
            streamingAlternate(alternate = 1, protocol = UAC2, interfaceNumber = 2) +
            uac2General(8, formats = 0x04) + isoEndpoint(0x03, ASYNC_DATA) +
            streamingAlternate(alternate = 2, protocol = UAC2, interfaceNumber = 2) +
            uac2General(1, formatType = 0x03) + isoEndpoint(0x03, ASYNC_DATA)

        assertEquals(listOf(4), usbAudioOutputChannelCounts(raw))
    }

    @Test
    fun `capture alternates and feedback endpoints contribute nothing`() {
        val raw = deviceDescriptor() +
            // 录音接口：IN 数据端点加 OUT 反馈端点
            streamingAlternate(alternate = 1, protocol = UAC2) + uac2General(8) +
            isoEndpoint(0x81, ASYNC_DATA) + isoEndpoint(0x02, FEEDBACK) +
            // 播放接口：OUT 数据端点加 IN 反馈端点
            streamingAlternate(alternate = 1, protocol = UAC2, interfaceNumber = 2) + uac2General(2) +
            isoEndpoint(0x03, ASYNC_DATA) + isoEndpoint(0x83, FEEDBACK) +
            // 非音频接口里的等时 OUT 端点
            interfaceDescriptor(3, 0, interfaceClass = 0xFF, subclass = 0x02, protocol = UAC2) +
            uac2General(6) + isoEndpoint(0x04, ASYNC_DATA)

        assertEquals(listOf(2), usbAudioOutputChannelCounts(raw))
    }

    @Test
    fun `unreadable or truncated descriptors report no channel counts`() {
        val valid = deviceDescriptor() +
            streamingAlternate(alternate = 1, protocol = UAC2) + uac2General(2) + isoEndpoint(0x01, ASYNC_DATA)

        assertEquals(emptyList<Int>(), usbAudioOutputChannelCounts(null))
        assertEquals(emptyList<Int>(), usbAudioOutputChannelCounts(ByteArray(0)))
        assertEquals(emptyList<Int>(), usbAudioOutputChannelCounts(byteArrayOf(0, 4, 1)))
        assertEquals("the endpoint is cut off, so the alternate never proves it can play",
            emptyList<Int>(), usbAudioOutputChannelCounts(valid.copyOf(valid.size - 3)))
        assertEquals("uac3 cluster descriptors are not parsed", emptyList<Int>(), usbAudioOutputChannelCounts(
            deviceDescriptor() + streamingAlternate(alternate = 1, protocol = 0x30) + uac2General(2) +
                isoEndpoint(0x01, ASYNC_DATA)
        ))
    }

    @Test
    fun `only isochronous data OUT endpoints carry playback audio`() {
        assertTrue(isIsochronousAudioDataOutEndpoint(address = 0x01, attributes = ASYNC_DATA))
        assertTrue(isIsochronousAudioDataOutEndpoint(address = 0x01, attributes = ADAPTIVE_DATA))
        assertFalse("feedback", isIsochronousAudioDataOutEndpoint(address = 0x01, attributes = FEEDBACK))
        assertFalse("implicit feedback data", isIsochronousAudioDataOutEndpoint(address = 0x01, attributes = 0x25))
        assertFalse("capture", isIsochronousAudioDataOutEndpoint(address = 0x81, attributes = ASYNC_DATA))
        assertFalse("bulk", isIsochronousAudioDataOutEndpoint(address = 0x01, attributes = 0x02))
    }

    private companion object {
        const val UAC1 = 0x00
        const val UAC2 = 0x20
        const val ASYNC_DATA = 0x05
        const val ADAPTIVE_DATA = 0x09
        const val FEEDBACK = 0x11
    }
}

internal fun uac2PlaybackDescriptors(vararg channels: Int): ByteArray =
    channels.foldIndexed(deviceDescriptor() + streamingAlternate(alternate = 0, protocol = 0x20)) { index, raw, count ->
        raw + streamingAlternate(alternate = index + 1, protocol = 0x20) + uac2General(count) + isoEndpoint(0x01, 0x05)
    }

private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

private fun deviceDescriptor(): ByteArray =
    bytes(18, 0x01, 0x00, 0x02, 0xEF, 0x02, 0x01, 64, 0x34, 0x12, 0x78, 0x56, 0x00, 0x01, 1, 2, 0, 1) +
        bytes(9, 0x02, 0x00, 0x00, 1, 1, 0, 0x80, 50)

private fun interfaceDescriptor(
    interfaceNumber: Int,
    alternate: Int,
    interfaceClass: Int,
    subclass: Int,
    protocol: Int
): ByteArray = bytes(9, 0x04, interfaceNumber, alternate, 1, interfaceClass, subclass, protocol, 0)

private fun streamingAlternate(alternate: Int, protocol: Int, interfaceNumber: Int = 1): ByteArray =
    interfaceDescriptor(interfaceNumber, alternate, interfaceClass = 0x01, subclass = 0x02, protocol = protocol)

private fun uac2General(channels: Int, formatType: Int = 0x01, formats: Int = 0x01): ByteArray =
    bytes(16, 0x24, 0x01, 0x02, 0x00, formatType, formats, 0x00, 0x00, 0x00, channels, 0x03, 0x00, 0x00, 0x00, 0)

private fun uac1General(formatTag: Int = 0x0001): ByteArray =
    bytes(7, 0x24, 0x01, 0x01, 0x01, formatTag and 0xFF, formatTag shr 8)

private fun uac1FormatTypeI(channels: Int): ByteArray =
    bytes(11, 0x24, 0x02, 0x01, channels, 2, 16, 1, 0x80, 0xBB, 0x00)

private fun isoEndpoint(address: Int, attributes: Int): ByteArray =
    bytes(7, 0x05, address, attributes, 0x00, 0x01, 1)
