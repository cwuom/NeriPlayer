package moe.ouom.neriplayer.core.player.usb.device

private const val DESCRIPTOR_TYPE_INTERFACE = 0x04
private const val DESCRIPTOR_TYPE_ENDPOINT = 0x05
private const val DESCRIPTOR_TYPE_CS_INTERFACE = 0x24
private const val INTERFACE_DESCRIPTOR_LENGTH = 9
private const val ENDPOINT_DESCRIPTOR_MIN_LENGTH = 7
private const val USB_CLASS_AUDIO = 0x01
private const val AUDIO_SUBCLASS_STREAMING = 0x02
private const val AUDIO_PROTOCOL_UAC1 = 0x00
private const val AUDIO_PROTOCOL_UAC2 = 0x20
private const val AS_SUBTYPE_GENERAL = 0x01
private const val AS_SUBTYPE_FORMAT_TYPE = 0x02
private const val FORMAT_TYPE_I = 0x01
private const val UAC1_FORMAT_TYPE_MIN_LENGTH = 8
private const val UAC1_FORMAT_TYPE_CHANNELS_OFFSET = 4
private const val UAC2_AS_GENERAL_LENGTH = 16
private const val UAC2_AS_GENERAL_CHANNELS_OFFSET = 10
private const val UAC2_AS_GENERAL_FORMAT_TYPE_OFFSET = 5
private const val UAC2_AS_GENERAL_FORMATS_OFFSET = 6
private const val UAC2_FORMAT_PCM_BIT = 0x01
private const val UAC1_AS_GENERAL_MIN_LENGTH = 7
private const val UAC1_AS_GENERAL_FORMAT_TAG_OFFSET = 5
private const val UAC1_FORMAT_TAG_PCM = 0x0001
private const val ENDPOINT_DIRECTION_IN = 0x80
private const val ENDPOINT_TRANSFER_TYPE_MASK = 0x03
private const val ENDPOINT_TRANSFER_ISOCHRONOUS = 0x01
private const val ENDPOINT_USAGE_MASK = 0x30
private const val ENDPOINT_USAGE_DATA = 0x00

/**
 * 等时端点的用途位：只有 data 端点承载音频，录音接口的 OUT 反馈端点（0x10）不能当播放端点。
 * 与 native 候选校验一致，隐式反馈数据端点（0x20）也不作为播放输出
 */
internal fun isIsochronousAudioDataOutEndpoint(address: Int, attributes: Int): Boolean =
    address and ENDPOINT_DIRECTION_IN == 0 &&
        attributes and ENDPOINT_TRANSFER_TYPE_MASK == ENDPOINT_TRANSFER_ISOCHRONOUS &&
        attributes and ENDPOINT_USAGE_MASK == ENDPOINT_USAGE_DATA

/**
 * 从 [android.hardware.usb.UsbDeviceConnection.getRawDescriptors] 里读出播放接口各备用设置的声道数。
 * 系统停用 USB 音频转接时没有能力报告，只能靠描述符知道 DAC 收几声道；
 * native 只打开 Type I PCM 的备用设置，浮点、压缩格式的声道数不算；
 * 解析不出来返回空列表，调用方退回逐个尝试
 */
internal fun usbAudioOutputChannelCounts(rawDescriptors: ByteArray?): List<Int> {
    val raw = rawDescriptors ?: return emptyList()
    val counts = LinkedHashSet<Int>()
    var streamingProtocol: Int? = null
    var settingChannels = 0
    var settingIsPcm = false
    var settingHasOutput = false

    fun commitSetting() {
        if (settingHasOutput && settingIsPcm && settingChannels > 0) counts += settingChannels
        settingChannels = 0
        settingIsPcm = false
        settingHasOutput = false
    }

    var offset = 0
    while (offset + 2 <= raw.size) {
        val length = raw.unsigned(offset)
        if (length < 2 || offset + length > raw.size) break
        when (raw.unsigned(offset + 1)) {
            DESCRIPTOR_TYPE_INTERFACE -> {
                commitSetting()
                streamingProtocol = if (length >= INTERFACE_DESCRIPTOR_LENGTH &&
                    raw.unsigned(offset + 5) == USB_CLASS_AUDIO &&
                    raw.unsigned(offset + 6) == AUDIO_SUBCLASS_STREAMING
                ) raw.unsigned(offset + 7) else null
            }
            DESCRIPTOR_TYPE_CS_INTERFACE -> streamingProtocol?.let { protocol ->
                classSpecificChannelCount(raw, offset, length, protocol)?.let { settingChannels = it }
                if (declaresTypeIPcm(raw, offset, length, protocol)) settingIsPcm = true
            }
            DESCRIPTOR_TYPE_ENDPOINT -> if (streamingProtocol != null &&
                length >= ENDPOINT_DESCRIPTOR_MIN_LENGTH &&
                isIsochronousAudioDataOutEndpoint(raw.unsigned(offset + 2), raw.unsigned(offset + 3))
            ) {
                settingHasOutput = true
            }
        }
        offset += length
    }
    commitSetting()
    return counts.toList()
}

private fun classSpecificChannelCount(raw: ByteArray, offset: Int, length: Int, protocol: Int): Int? {
    if (length < 3) return null
    val subtype = raw.unsigned(offset + 2)
    return when {
        protocol == AUDIO_PROTOCOL_UAC1 && subtype == AS_SUBTYPE_FORMAT_TYPE &&
            length >= UAC1_FORMAT_TYPE_MIN_LENGTH && raw.unsigned(offset + 3) == FORMAT_TYPE_I ->
            raw.unsigned(offset + UAC1_FORMAT_TYPE_CHANNELS_OFFSET)
        protocol == AUDIO_PROTOCOL_UAC2 && subtype == AS_SUBTYPE_GENERAL &&
            length >= UAC2_AS_GENERAL_LENGTH ->
            raw.unsigned(offset + UAC2_AS_GENERAL_CHANNELS_OFFSET)
        else -> null
    }?.takeIf { it > 0 }
}

/** UAC1 的格式标签在 AS_GENERAL 里；UAC2 的 AS_GENERAL 同时给出格式类型和格式位图 */
private fun declaresTypeIPcm(raw: ByteArray, offset: Int, length: Int, protocol: Int): Boolean {
    if (length < 3 || raw.unsigned(offset + 2) != AS_SUBTYPE_GENERAL) return false
    return when (protocol) {
        AUDIO_PROTOCOL_UAC1 -> length >= UAC1_AS_GENERAL_MIN_LENGTH &&
            raw.unsigned(offset + UAC1_AS_GENERAL_FORMAT_TAG_OFFSET) or
            (raw.unsigned(offset + UAC1_AS_GENERAL_FORMAT_TAG_OFFSET + 1) shl 8) == UAC1_FORMAT_TAG_PCM
        AUDIO_PROTOCOL_UAC2 -> length >= UAC2_AS_GENERAL_LENGTH &&
            raw.unsigned(offset + UAC2_AS_GENERAL_FORMAT_TYPE_OFFSET) == FORMAT_TYPE_I &&
            raw.unsigned(offset + UAC2_AS_GENERAL_FORMATS_OFFSET) and UAC2_FORMAT_PCM_BIT != 0
        else -> false
    }
}

private fun ByteArray.unsigned(index: Int): Int = this[index].toInt() and 0xFF
