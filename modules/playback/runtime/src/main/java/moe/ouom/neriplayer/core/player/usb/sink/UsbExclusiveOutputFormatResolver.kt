@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.usb.sink

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.usb.PlayerManagerUsbExclusiveHostPort
import moe.ouom.neriplayer.core.player.usb.UsbExclusivePlayerHost
import moe.ouom.neriplayer.core.player.usb.device.UsbExclusiveDeviceSelectionOutcome
import moe.ouom.neriplayer.core.player.usb.device.isSystemUsbAudioRoutingAbsent
import moe.ouom.neriplayer.core.player.usb.device.permittedUsbAudioOutputChannelCounts
import moe.ouom.neriplayer.core.player.usb.device.selectUsbExclusiveDevice
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveBitDepthMode
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveSampleRateMode
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusiveUnsupportedFormatPolicy

internal data class ResolvedUsbOutputFormat(
    val sampleRate: Int,
    val channelCount: Int,
    val bitDepth: Int,
    val subslotBytes: Int,
    val bufferDurationMs: Int,
    val description: String,
    val alternativeSampleRates: List<Int> = emptyList(),
    val allowBitDepthFallback: Boolean = true,
    val alternativeChannelCounts: List<Int> = emptyList()
)

internal data class UsbOutputFormatResolution(
    val format: ResolvedUsbOutputFormat? = null,
    val error: String? = null
)

internal data class PreparedUsbInputPcmFormat(
    val encoding: Int,
    val bytesPerSample: Int
)

/**
 * 比特完美按音源采样率和位深申请 DAC 格式，固定采样率/位深会引入重采样或截断；
 * 兼容回退仍然保留，DAC 不支持音源格式时继续出声，由状态页如实提示
 */
internal fun UsbExclusivePreferences.withBitPerfectSourceFormat(): UsbExclusivePreferences =
    if (bitPerfect) {
        copy(sampleRateMode = UsbExclusiveSampleRateMode.FOLLOW_SOURCE, bitDepthMode = UsbExclusiveBitDepthMode.AUTO)
    } else {
        this
    }

internal fun describeUsbInputFormat(
    sampleRate: Int,
    channelCount: Int,
    encoding: Int
): String = "rate=$sampleRate channels=$channelCount encoding=$encoding"

internal object UsbExclusiveOutputFormatResolver {
    private const val DEFAULT_USB_EXCLUSIVE_DEVICE_KEY = "auto"
    private const val MAX_COMPATIBLE_FALLBACK_SAMPLE_RATES = 12
    private const val STEREO_CHANNELS = 2
    private val host: UsbExclusivePlayerHost = PlayerManagerUsbExclusiveHostPort

    private data class OutputDescription(
        val sampleRate: Int,
        val channelCount: Int,
        val bitDepth: Int,
        val subslotBytes: Int
    )

    private data class ParsedUsbExclusiveDeviceKey(
        val label: String
    )

    private fun isUsbOutputType(type: Int): Boolean {
        return type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET
    }

    private fun AudioDeviceInfo.matchesUsbExclusiveDeviceKey(deviceKey: String): Boolean {
        if (deviceKey == DEFAULT_USB_EXCLUSIVE_DEVICE_KEY) return true
        val selection = parseUsbExclusiveDeviceKey(deviceKey) ?: return false
        // 精确相等,避免子串误命中(如键 "dac" 命中 "dac_pro"),与 host 侧精确匹配对齐
        val normalizedProduct = normalizedDeviceLabel(productName?.toString().orEmpty())
        return normalizedProduct.isNotBlank() && normalizedProduct == selection.label
    }

    private fun parseUsbExclusiveDeviceKey(deviceKey: String): ParsedUsbExclusiveDeviceKey? {
        val parts = deviceKey.split(':', limit = 4)
        if (parts.size != 4 || parts[0] != "usb") return null
        val label = parts[3].takeIf(String::isNotBlank) ?: return null
        return ParsedUsbExclusiveDeviceKey(label = label)
    }

    private fun normalizedDeviceLabel(value: String): String {
        return value.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
    }

    fun resolve(
        context: Context,
        inputSampleRate: Int,
        inputChannelCount: Int,
        inputEncoding: Int,
        resolvedDeviceKey: String? = null
    ): UsbOutputFormatResolution {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return failure("audio_manager_unavailable")
        val preferences = if (host.isPlayerInitialized()) {
            host.usbExclusivePreferences
        } else {
            UsbExclusivePreferences()
        }.withBitPerfectSourceFormat()
        val usbOutputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { device -> device.isSink && isUsbOutputType(device.type) }
            .sortedBy(AudioDeviceInfo::getId)
        // 优先使用 host 侧已选中设备的具体 key,使能力查询与音频输出指向同一设备;
        // 缺省再回退设置项; auto 且在场多个不同物理设备时拒绝而非静默取首个
        val effectiveDeviceKey = resolvedDeviceKey?.takeIf { it.isNotBlank() }
            ?: preferences.selectedDeviceKey
        // 同一物理 DAC 可能暴露多个 AudioDeviceInfo(不同 type),按 label 归组取代表,
        // 避免把单设备误判为多设备
        val representativeOutputs = usbOutputs
            .groupBy { normalizedDeviceLabel(it.productName?.toString().orEmpty()) }
            .values
            .map { it.first() }
        val selection = selectUsbExclusiveDevice(
            candidates = representativeOutputs,
            selectedDeviceKey = effectiveDeviceKey,
            allowSingleFallback = true
        ) { device -> device.matchesUsbExclusiveDeviceKey(effectiveDeviceKey) }
        val output = when (selection.outcome) {
            UsbExclusiveDeviceSelectionOutcome.SELECTED ->
                selection.device?.let(::ReportedUsbOutput)
            UsbExclusiveDeviceSelectionOutcome.AMBIGUOUS ->
                return failure("ambiguous_multiple_system_usb_audio_outputs")
            UsbExclusiveDeviceSelectionOutcome.NONE ->
                routingAbsentOutput(context, representativeOutputs, effectiveDeviceKey)
        } ?: return failure("no_selected_system_usb_audio_output")

        val reportedRates = output.sampleRates
        val sampleRateCandidates = nativeSampleRateCandidates(
            preferences = preferences,
            inputSampleRate = inputSampleRate,
            reportedSampleRates = reportedRates
        )
        val resolvedRate = sampleRateCandidates.firstOrNull()
            ?: return failure("invalid_source_sample_rate")

        val sourceBitDepth = sourceBitDepthForEncoding(inputEncoding)
            ?: return failure("unsupported_input_encoding:$inputEncoding")
        val resolvedBitDepth = preferredNativeBitDepth(preferences, sourceBitDepth)
            ?: return failure(
                "bit_depth_unsupported:requested=$sourceBitDepth native=16,24,32"
            )

        val reportedChannels = output.channelCounts
        val channelCandidates = channelCandidates(preferences, inputChannelCount, output)
        val resolvedChannels = channelCandidates.firstOrNull() ?: return failure(
            "channel_count_unsupported:input=$inputChannelCount supported=$reportedChannels"
        )
        val subslotBytes = when (resolvedBitDepth) {
            16 -> 2
            24 -> 3
            32 -> 4
            else -> return failure("native_bit_depth_unsupported:$resolvedBitDepth")
        }
        return UsbOutputFormatResolution(
            format = ResolvedUsbOutputFormat(
                sampleRate = resolvedRate,
                channelCount = resolvedChannels,
                bitDepth = resolvedBitDepth,
                subslotBytes = subslotBytes,
                bufferDurationMs = preferences.reservedBufferDurationMs(),
                description = buildDescription(
                    sampleRate = resolvedRate,
                    channelCount = resolvedChannels,
                    bitDepth = resolvedBitDepth,
                    subslotBytes = subslotBytes,
                    rateMode = preferences.sampleRateMode.storageValue,
                    bitMode = preferences.bitDepthMode.storageValue,
                    policy = preferences.unsupportedFormatPolicy.storageValue
                ),
                alternativeSampleRates = sampleRateCandidates.drop(1),
                alternativeChannelCounts = channelCandidates.drop(1),
                allowBitDepthFallback = preferences.bitDepthCompatibilityEnabled &&
                    preferences.unsupportedFormatPolicy ==
                    UsbExclusiveUnsupportedFormatPolicy.CLOSEST_SUPPORTED
            )
        )
    }

    /** 系统报告的 DAC 能力；停用 USB 音频转接时没有这份报告，交给 native 按描述符逐个校验 */
    private class ReportedUsbOutput(
        val sampleRates: List<Int>,
        val channelCounts: List<Int>,
        /** 声道数是从 DAC 描述符读的：只知道有哪些声道数，不知道各自配哪些采样率 */
        val channelsFromDescriptors: Boolean = false
    ) {
        constructor(device: AudioDeviceInfo) : this(
            sampleRates = device.sampleRates.filter { it > 0 },
            channelCounts = device.channelCounts.filter { it > 0 }
        )
    }

    /**
     * 系统报告了声道能力就按它选一个。没有任何声道信息时不知道 DAC 收几声道，
     * 声道兼容开启时先试立体声再试原声道，交给 native 按描述符逐个校验，单声道 DAC 也能打开。
     * 描述符读出的声道数不带采样率：单声道 44.1 kHz 加立体声 48 kHz 的声卡，首选的立体声在
     * 源采样率下打不开，所以其余允许的声道数留作备选
     */
    private fun channelCandidates(
        preferences: UsbExclusivePreferences,
        inputChannelCount: Int,
        output: ReportedUsbOutput
    ): List<Int> {
        val reportedChannels = output.channelCounts
        val resolved = preferences.resolveChannelCount(inputChannelCount, reportedChannels) ?: return emptyList()
        if (!preferences.channelCompatibilityEnabled) return listOf(resolved)
        if (reportedChannels.isEmpty()) return listOf(STEREO_CHANNELS, resolved).distinct()
        if (!output.channelsFromDescriptors) return listOf(resolved)
        val candidates = mutableListOf(resolved)
        val remaining = reportedChannels.filterTo(mutableListOf()) { it > 0 && it != resolved }
        while (remaining.isNotEmpty()) {
            val next = preferences.resolveChannelCount(inputChannelCount, remaining) ?: break
            candidates += next
            remaining -= next
        }
        return candidates
    }

    private fun routingAbsentOutput(
        context: Context,
        systemUsbOutputs: List<AudioDeviceInfo>,
        deviceKey: String
    ): ReportedUsbOutput? {
        if (systemUsbOutputs.isNotEmpty()) return null
        if (!isSystemUsbAudioRoutingAbsent(context, deviceKey)) return null
        // 系统不报告能力时按 DAC 自己的描述符取声道数，只有多声道备用设置的声卡才打得开
        return ReportedUsbOutput(
            sampleRates = standardUsbAudioSampleRates,
            channelCounts = permittedUsbAudioOutputChannelCounts(context, deviceKey),
            channelsFromDescriptors = true
        )
    }

    private fun failure(error: String): UsbOutputFormatResolution {
        return UsbOutputFormatResolution(error = error)
    }

    internal fun sourceBitDepthForEncoding(encoding: Int): Int? {
        return when (encoding) {
            C.ENCODING_PCM_8BIT -> 8
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
            // Media3 float 保留了源音频的完整精度, 优先按 32-bit 申请原生 USB 输出
            C.ENCODING_PCM_FLOAT -> 32
            else -> null
        }
    }

    internal fun nativeSampleRateCandidates(
        preferences: UsbExclusivePreferences,
        inputSampleRate: Int,
        reportedSampleRates: Collection<Int>
    ): List<Int> {
        val requested = preferences.sampleRateMode.requestedSampleRateHz(inputSampleRate)
            ?: return emptyList()
        val normalizedReported = reportedSampleRates
            .asSequence()
            .filter { it > 0 }
            .distinct()
            .toList()
        if (!preferences.canTryCompatibleSampleRateFallbacks()) {
            return listOf(requested)
        }
        return buildList {
            add(requested)
            addAll(
                normalizedReported
                    .asSequence()
                    .filterNot { it == requested }
                    .sortedWith(sampleRateFallbackComparator(requested, preferences))
                    .take(MAX_COMPATIBLE_FALLBACK_SAMPLE_RATES)
                    .toList()
            )
        }.distinct()
    }

    private fun UsbExclusivePreferences.canTryCompatibleSampleRateFallbacks(): Boolean {
        return sampleRateCompatibilityEnabled &&
            unsupportedFormatPolicy == UsbExclusiveUnsupportedFormatPolicy.CLOSEST_SUPPORTED
    }

    private fun sampleRateFallbackComparator(
        requestedRate: Int,
        preferences: UsbExclusivePreferences
    ): Comparator<Int> {
        val requestedFamily = if (
            preferences.sampleRateMode == UsbExclusiveSampleRateMode.FOLLOW_SOURCE
        ) {
            sampleRateFamily(requestedRate)
        } else {
            null
        }
        return compareBy<Int> {
            if (requestedFamily != null && sampleRateFamily(it) != requestedFamily) 1 else 0
        }.thenBy { kotlin.math.abs(it.toLong() - requestedRate.toLong()) }
            .thenByDescending { it }
    }

    private fun sampleRateFamily(sampleRateHz: Int): Int? {
        return when {
            sampleRateHz > 0 && sampleRateHz % 44_100 == 0 -> 44_100
            sampleRateHz > 0 && sampleRateHz % 48_000 == 0 -> 48_000
            else -> null
        }
    }

    internal fun preferredNativeBitDepth(
        preferences: UsbExclusivePreferences,
        sourceBitDepth: Int
    ): Int? {
        val requested = preferences.bitDepthMode.requestedBitDepth(sourceBitDepth) ?: return null
        if (requested in nativePcmBitDepths) return requested
        if (
            preferences.bitDepthCompatibilityEnabled &&
            preferences.unsupportedFormatPolicy ==
            UsbExclusiveUnsupportedFormatPolicy.CLOSEST_SUPPORTED
        ) {
            return nativePcmBitDepths.minByOrNull { bitDepth ->
                kotlin.math.abs(bitDepth - requested)
            }
        }
        return null
    }

    internal fun pcmBytesPerSampleForEncoding(encoding: Int): Int? {
        return when (encoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_32BIT_BIG_ENDIAN,
            C.ENCODING_PCM_FLOAT -> 4
            else -> null
        }
    }

    internal fun preparedInputPcmFormat(
        inputEncoding: Int,
        outputFormat: ResolvedUsbOutputFormat,
        inputSampleRate: Int = outputFormat.sampleRate
    ): PreparedUsbInputPcmFormat? {
        if (inputEncoding != C.ENCODING_PCM_FLOAT) {
            val bytesPerSample = pcmBytesPerSampleForEncoding(inputEncoding) ?: return null
            return PreparedUsbInputPcmFormat(
                encoding = inputEncoding,
                bytesPerSample = bytesPerSample
            )
        }
        // 需要重采样时把浮点直接交给原生，插值后只量化一次，也省掉播放线程逐样本转换
        if (inputSampleRate != outputFormat.sampleRate) {
            return PreparedUsbInputPcmFormat(encoding = C.ENCODING_PCM_FLOAT, bytesPerSample = 4)
        }
        return when (outputFormat.subslotBytes) {
            2 -> PreparedUsbInputPcmFormat(
                encoding = C.ENCODING_PCM_16BIT,
                bytesPerSample = 2
            )
            3 -> PreparedUsbInputPcmFormat(
                encoding = C.ENCODING_PCM_24BIT,
                bytesPerSample = 3
            )
            4 -> PreparedUsbInputPcmFormat(
                encoding = C.ENCODING_PCM_32BIT,
                bytesPerSample = 4
            )
            else -> null
        }
    }

    internal fun preparedInputPcmFormat(
        inputEncoding: Int,
        outputDescription: String,
        inputSampleRate: Int? = null
    ): PreparedUsbInputPcmFormat? {
        val output = parseOutputDescription(outputDescription) ?: return null
        return preparedInputPcmFormat(
            inputEncoding = inputEncoding,
            outputFormat = ResolvedUsbOutputFormat(
                sampleRate = output.sampleRate,
                channelCount = output.channelCount,
                bitDepth = output.bitDepth,
                subslotBytes = output.subslotBytes,
                bufferDurationMs = 0,
                description = outputDescription
            ),
            inputSampleRate = inputSampleRate ?: output.sampleRate
        )
    }

    internal fun openCandidates(
        preferred: ResolvedUsbOutputFormat
    ): List<ResolvedUsbOutputFormat> {
        val candidates = LinkedHashMap<String, ResolvedUsbOutputFormat>()
        val rateMode = candidateRateMode(preferred.description)
        val bitMode = candidateBitMode(preferred.description)
        val policy = candidatePolicy(preferred.description)
        val allowBitDepthFallback = preferred.allowBitDepthFallback &&
            policy != "system_fallback"
        val candidateRates = buildList {
            add(preferred.sampleRate)
            addAll(preferred.alternativeSampleRates)
        }.filter { it > 0 }.distinct()

        val candidateChannels = (listOf(preferred.channelCount) + preferred.alternativeChannelCounts)
            .filter { it > 0 }.distinct()

        fun addCandidate(sampleRate: Int, bitDepth: Int, subslotBytes: Int, channelCount: Int) {
            val normalizedSubslotBytes = subslotBytes.coerceAtLeast((bitDepth + 7) / 8)
            val candidate = preferred.copy(
                sampleRate = sampleRate,
                channelCount = channelCount,
                bitDepth = bitDepth,
                subslotBytes = normalizedSubslotBytes,
                description = buildDescription(
                    sampleRate = sampleRate,
                    channelCount = channelCount,
                    bitDepth = bitDepth,
                    subslotBytes = normalizedSubslotBytes,
                    rateMode = rateMode,
                    bitMode = bitMode,
                    policy = policy
                )
            )
            candidates.putIfAbsent(candidate.description, candidate)
        }

        val layouts = candidateBitLayouts(preferred, allowBitDepthFallback)
        candidateRates.forEach { sampleRate ->
            layouts.forEach { layout ->
                // 同一采样率和位深下先换声道数，声道不匹配比降采样率代价小
                candidateChannels.forEach { channels ->
                    addCandidate(sampleRate, layout.bitDepth, layout.subslotBytes, channels)
                }
            }
        }
        return candidates.values.toList()
    }

    private data class CandidateBitLayout(val bitDepth: Int, val subslotBytes: Int)

    private fun candidateBitLayouts(
        preferred: ResolvedUsbOutputFormat,
        allowBitDepthFallback: Boolean
    ): List<CandidateBitLayout> {
        val primary: List<CandidateBitLayout>
        val fallback: List<CandidateBitLayout>
        when (preferred.bitDepth) {
            24 -> {
                primary = listOf(
                    CandidateBitLayout(24, preferred.subslotBytes),
                    CandidateBitLayout(24, 4),
                    CandidateBitLayout(24, 3)
                )
                fallback = listOf(CandidateBitLayout(32, 4), CandidateBitLayout(16, 2))
            }
            32 -> {
                primary = listOf(CandidateBitLayout(32, 4))
                fallback = listOf(CandidateBitLayout(24, 3), CandidateBitLayout(24, 4), CandidateBitLayout(16, 2))
            }
            16 -> {
                primary = listOf(CandidateBitLayout(16, 2))
                fallback = listOf(CandidateBitLayout(24, 3), CandidateBitLayout(24, 4), CandidateBitLayout(32, 4))
            }
            else -> return emptyList()
        }
        return if (allowBitDepthFallback) primary + fallback else primary
    }

    private fun candidateRateMode(description: String): String {
        return description.valueAfterDescriptionKey("rateMode") ?: "follow_source"
    }

    private fun candidateBitMode(description: String): String {
        return description.valueAfterDescriptionKey("bitMode") ?: "auto"
    }

    private fun candidatePolicy(description: String): String {
        return description.valueAfterDescriptionKey("policy") ?: "closest_supported"
    }

    internal fun canReuseEquivalentOutput(
        currentDescription: String,
        preferredDescription: String
    ): Boolean {
        if (currentDescription == preferredDescription) {
            return true
        }
        val current = parseOutputDescription(currentDescription) ?: return false
        val preferred = parseOutputDescription(preferredDescription) ?: return false
        if (current.sampleRate != preferred.sampleRate ||
            current.channelCount != preferred.channelCount ||
            current.bitDepth != preferred.bitDepth
        ) {
            return false
        }
        return current.subslotBytes == preferred.subslotBytes
    }

    internal fun outputFormatFromDescription(
        description: String,
        bufferDurationMs: Int
    ): ResolvedUsbOutputFormat? {
        val output = parseOutputDescription(description) ?: return null
        return ResolvedUsbOutputFormat(
            sampleRate = output.sampleRate,
            channelCount = output.channelCount,
            bitDepth = output.bitDepth,
            subslotBytes = output.subslotBytes,
            bufferDurationMs = bufferDurationMs,
            description = description
        )
    }

    private fun parseOutputDescription(description: String): OutputDescription? {
        val sampleRate = description.valueAfterDescriptionKey("rate")?.toIntOrNull()
            ?: return null
        val channelCount = description.valueAfterDescriptionKey("channels")?.toIntOrNull()
            ?: return null
        val bitDepth = description.valueAfterDescriptionKey("bits")?.toIntOrNull()
            ?: return null
        val subslotBytes = description.valueAfterDescriptionKey("subslot")?.toIntOrNull()
            ?: return null
        return OutputDescription(
            sampleRate = sampleRate,
            channelCount = channelCount,
            bitDepth = bitDepth,
            subslotBytes = subslotBytes
        )
    }

    private fun String.valueAfterDescriptionKey(key: String): String? {
        val regex = Regex("(?:^|\\s)${Regex.escape(key)}=([^\\s]+)")
        return regex.find(this)?.groupValues?.getOrNull(1)
    }

    private fun buildDescription(
        sampleRate: Int,
        channelCount: Int,
        bitDepth: Int,
        subslotBytes: Int,
        rateMode: String,
        bitMode: String,
        policy: String
    ): String {
        return "rate=$sampleRate channels=$channelCount bits=$bitDepth subslot=$subslotBytes " +
            "rateMode=$rateMode bitMode=$bitMode policy=$policy"
    }

    private val nativePcmBitDepths = listOf(16, 24, 32)

    // 兼容回退的候选速率；native 打开时按 DAC 描述符逐个校验，不支持的会被跳过
    private val standardUsbAudioSampleRates = listOf(
        44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000
    )
}
