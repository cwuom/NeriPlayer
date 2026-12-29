package moe.ouom.neriplayer.data.model.settings.usb

import kotlin.math.abs

const val DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_MODE = "follow_source"
const val DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_MODE = "auto"
const val DEFAULT_USB_EXCLUSIVE_BIT_PERFECT = false
const val DEFAULT_USB_EXCLUSIVE_BUFFER_PROFILE = "stable"
const val DEFAULT_USB_EXCLUSIVE_UNSUPPORTED_FORMAT_POLICY = "closest_supported"
const val DEFAULT_USB_EXCLUSIVE_DEVICE_KEY = "auto"
const val DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY = true
const val DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY = true
const val DEFAULT_USB_EXCLUSIVE_CHANNEL_COMPATIBILITY = true
const val DEFAULT_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS = 250
const val DEFAULT_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS = 1500
const val MIN_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS = 100
const val MIN_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS = 200
const val MIN_USB_EXCLUSIVE_BUFFER_MS = MIN_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS
const val MAX_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS = 1000
const val MAX_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS = 3000
const val MAX_USB_EXCLUSIVE_BUFFER_MS = MAX_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS
const val USB_EXCLUSIVE_BUFFER_STEP_MS = 50
const val DEFAULT_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS = -6
const val MIN_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS = -24
const val MAX_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS = -1
const val USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_STEP_DB = 1
const val MAX_USB_EXCLUSIVE_CHANNELS = 8

enum class UsbExclusiveSampleRateMode(
    val storageValue: String,
    val sampleRateHz: Int?
) {
    FOLLOW_SOURCE("follow_source", null),
    RATE_44100("44100", 44_100),
    RATE_48000("48000", 48_000),
    RATE_88200("88200", 88_200),
    RATE_96000("96000", 96_000),
    RATE_176400("176400", 176_400),
    RATE_192000("192000", 192_000),
    RATE_352800("352800", 352_800),
    RATE_384000("384000", 384_000);

    fun requestedSampleRateHz(sourceSampleRateHz: Int): Int? {
        return sampleRateHz ?: sourceSampleRateHz.takeIf { it > 0 }
    }

    companion object {
        fun fromStorageValue(value: String?): UsbExclusiveSampleRateMode {
            return entries.findStoredValue(value, UsbExclusiveSampleRateMode::storageValue)
                ?: FOLLOW_SOURCE
        }
    }
}

enum class UsbExclusiveBitDepthMode(
    val storageValue: String,
    val bitDepth: Int?
) {
    AUTO("auto", null),
    BIT_16("16", 16),
    BIT_24("24", 24),
    BIT_32("32", 32);

    fun requestedBitDepth(sourceBitDepth: Int): Int? {
        return bitDepth ?: sourceBitDepth.takeIf { it > 0 }
    }

    companion object {
        fun fromStorageValue(value: String?): UsbExclusiveBitDepthMode {
            return entries.findStoredValue(value, UsbExclusiveBitDepthMode::storageValue) ?: AUTO
        }
    }
}

enum class UsbExclusiveBufferProfile(
    val storageValue: String,
    val bufferDurationMs: Int
) {
    LOW_LATENCY("low_latency", 3000),
    BALANCED("balanced", 5000),
    STABLE("stable", 12000);

    companion object {
        fun fromStorageValue(value: String?): UsbExclusiveBufferProfile {
            return entries.findStoredValue(value, UsbExclusiveBufferProfile::storageValue)
                ?: STABLE
        }
    }
}

enum class UsbExclusiveUnsupportedFormatPolicy(val storageValue: String) {
    SYSTEM_FALLBACK("system_fallback"),
    CLOSEST_SUPPORTED("closest_supported");

    companion object {
        fun fromStorageValue(value: String?): UsbExclusiveUnsupportedFormatPolicy {
            return entries.findStoredValue(
                value,
                UsbExclusiveUnsupportedFormatPolicy::storageValue
            ) ?: CLOSEST_SUPPORTED
        }
    }
}

data class UsbExclusivePreferences(
    val selectedDeviceKey: String = DEFAULT_USB_EXCLUSIVE_DEVICE_KEY,
    val sampleRateMode: UsbExclusiveSampleRateMode = UsbExclusiveSampleRateMode.FOLLOW_SOURCE,
    val bitDepthMode: UsbExclusiveBitDepthMode = UsbExclusiveBitDepthMode.AUTO,
    val bitPerfect: Boolean = DEFAULT_USB_EXCLUSIVE_BIT_PERFECT,
    val bufferProfile: UsbExclusiveBufferProfile = UsbExclusiveBufferProfile.STABLE,
    val unsupportedFormatPolicy: UsbExclusiveUnsupportedFormatPolicy =
        UsbExclusiveUnsupportedFormatPolicy.CLOSEST_SUPPORTED,
    val sampleRateCompatibilityEnabled: Boolean =
        DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY,
    val bitDepthCompatibilityEnabled: Boolean =
        DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY,
    val channelCompatibilityEnabled: Boolean =
        DEFAULT_USB_EXCLUSIVE_CHANNEL_COMPATIBILITY,
    val foregroundBufferMs: Int = DEFAULT_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS,
    val backgroundBufferMs: Int = DEFAULT_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS,
    val volumeRiskThresholdDbfs: Int = DEFAULT_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS
) {
    fun resolveSampleRateHz(
        sourceSampleRateHz: Int,
        supportedSampleRatesHz: Collection<Int>
    ): Int? {
        val requested = sampleRateMode.requestedSampleRateHz(sourceSampleRateHz) ?: return null
        val normalizedSupported = supportedSampleRatesHz
            .asSequence()
            .filter { it > 0 }
            .distinct()
            .toList()
        if (!sampleRateCompatibilityEnabled) {
            return requested.takeIf { it in normalizedSupported }
        }
        if (
            sampleRateMode == UsbExclusiveSampleRateMode.FOLLOW_SOURCE &&
            unsupportedFormatPolicy == UsbExclusiveUnsupportedFormatPolicy.CLOSEST_SUPPORTED &&
            requested !in normalizedSupported
        ) {
            val sourceFamily = sampleRateFamily(requested)
            if (sourceFamily != null) {
                normalizedSupported
                    .filter { sampleRateFamily(it) == sourceFamily }
                    .nearestTo(requested)
                    ?.let { return it }
            }
        }
        return resolveSupportedValue(
            requested = requested,
            supportedValues = normalizedSupported,
            unsupportedFormatPolicy = unsupportedFormatPolicy
        )
    }

    fun resolveBitDepth(
        sourceBitDepth: Int,
        supportedBitDepths: Collection<Int>
    ): Int? {
        val requested = bitDepthMode.requestedBitDepth(sourceBitDepth) ?: return null
        val normalizedSupported = supportedBitDepths
            .asSequence()
            .filter { it > 0 }
            .distinct()
            .toList()
        if (!bitDepthCompatibilityEnabled) {
            return requested.takeIf { it in normalizedSupported }
        }
        if (bitDepthMode == UsbExclusiveBitDepthMode.AUTO) {
            normalizedSupported
                .filter { it >= requested }
                .minOrNull()
                ?.let { return it }
        }
        return resolveSupportedValue(
            requested = requested,
            supportedValues = normalizedSupported,
            unsupportedFormatPolicy = unsupportedFormatPolicy
        )
    }

    fun resolveChannelCount(
        sourceChannelCount: Int,
        supportedChannelCounts: Collection<Int>
    ): Int? {
        val normalizedSupported = supportedChannelCounts
            .asSequence()
            .filter { it > 0 }
            .distinct()
            .toList()
        if (normalizedSupported.isEmpty()) {
            // 没有能力报告时只能确定 1、2 声道原样可送；多声道源压成立体声属于声道转换，兼容关闭时不做
            return sourceChannelCount.takeIf { it in 1..2 } ?: 2.takeIf { channelCompatibilityEnabled }
        }
        if (!channelCompatibilityEnabled) {
            return sourceChannelCount.takeIf { it in normalizedSupported && it in 1..2 }
        }
        return when {
            2 in normalizedSupported -> 2
            sourceChannelCount in normalizedSupported && sourceChannelCount in 1..2 ->
                sourceChannelCount
            // 只有多声道模式的声卡用最少的声道数，立体声送前两个声道、其余补零
            else -> normalizedSupported.filter { it in 3..MAX_USB_EXCLUSIVE_CHANNELS }.minOrNull()
        }
    }

    fun bufferDurationMs(appInForeground: Boolean): Int {
        val requested = if (appInForeground) foregroundBufferMs else backgroundBufferMs
        return if (appInForeground) {
            normalizeUsbExclusiveForegroundBufferMs(requested)
        } else {
            normalizeUsbExclusiveBackgroundBufferMs(requested)
        }
    }

    fun reservedBufferDurationMs(): Int {
        return maxOf(
            normalizeUsbExclusiveForegroundBufferMs(foregroundBufferMs),
            normalizeUsbExclusiveBackgroundBufferMs(backgroundBufferMs)
        )
    }

    companion object {
        fun fromStorageValues(
            sampleRateMode: String?,
            bitDepthMode: String?,
            bufferProfile: String?,
            unsupportedFormatPolicy: String?,
            bitPerfect: Boolean? = null,
            selectedDeviceKey: String? = null,
            sampleRateCompatibilityEnabled: Boolean? = null,
            bitDepthCompatibilityEnabled: Boolean? = null,
            channelCompatibilityEnabled: Boolean? = null,
            foregroundBufferMs: Int? = null,
            backgroundBufferMs: Int? = null,
            volumeRiskThresholdDbfs: Int? = null
        ): UsbExclusivePreferences {
            val parsedBufferProfile = UsbExclusiveBufferProfile.fromStorageValue(bufferProfile)
            val hasValidStoredBufferProfile = bufferProfile
                ?.trim()
                ?.let { storedValue ->
                    UsbExclusiveBufferProfile.entries.any { profile ->
                        profile.storageValue.equals(storedValue, ignoreCase = true) ||
                            profile.name.equals(storedValue, ignoreCase = true)
                    }
                } == true
            val parsed = UsbExclusivePreferences(
                selectedDeviceKey = normalizeUsbExclusiveDeviceKey(selectedDeviceKey),
                sampleRateMode = UsbExclusiveSampleRateMode.fromStorageValue(sampleRateMode),
                bitDepthMode = UsbExclusiveBitDepthMode.fromStorageValue(bitDepthMode),
                bitPerfect = bitPerfect ?: DEFAULT_USB_EXCLUSIVE_BIT_PERFECT,
                bufferProfile = parsedBufferProfile,
                unsupportedFormatPolicy = UsbExclusiveUnsupportedFormatPolicy.fromStorageValue(
                    unsupportedFormatPolicy
                ),
                sampleRateCompatibilityEnabled = sampleRateCompatibilityEnabled
                    ?: DEFAULT_USB_EXCLUSIVE_SAMPLE_RATE_COMPATIBILITY,
                bitDepthCompatibilityEnabled = bitDepthCompatibilityEnabled
                    ?: DEFAULT_USB_EXCLUSIVE_BIT_DEPTH_COMPATIBILITY,
                channelCompatibilityEnabled = channelCompatibilityEnabled
                    ?: DEFAULT_USB_EXCLUSIVE_CHANNEL_COMPATIBILITY,
                foregroundBufferMs = normalizeUsbExclusiveForegroundBufferMs(
                    foregroundBufferMs ?: if (hasValidStoredBufferProfile) {
                        parsedBufferProfile.bufferDurationMs
                    } else {
                        DEFAULT_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS
                    }
                ),
                backgroundBufferMs = normalizeUsbExclusiveBackgroundBufferMs(
                    backgroundBufferMs ?: DEFAULT_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS
                ),
                volumeRiskThresholdDbfs = normalizeUsbExclusiveVolumeRiskThresholdDbfs(
                    volumeRiskThresholdDbfs ?: DEFAULT_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS
                )
            )
            val legacyDefaultPolicy = unsupportedFormatPolicy == null &&
                parsed.sampleRateMode == UsbExclusiveSampleRateMode.FOLLOW_SOURCE &&
                parsed.bitDepthMode == UsbExclusiveBitDepthMode.AUTO &&
                parsed.bufferProfile == UsbExclusiveBufferProfile.BALANCED &&
                parsed.unsupportedFormatPolicy == UsbExclusiveUnsupportedFormatPolicy.SYSTEM_FALLBACK
            return if (legacyDefaultPolicy) {
                parsed.copy(
                    unsupportedFormatPolicy = UsbExclusiveUnsupportedFormatPolicy.CLOSEST_SUPPORTED
                )
            } else {
                parsed
            }
        }
    }
}

/** 没有产品名的设备只能按型号识别，规范化后的名称不含 @，不会和真实名称冲突 */
const val UNNAMED_USB_EXCLUSIVE_DEVICE_LABEL = "@vidpid"

// 旧版把无名设备记成插入时的路径，换个接口或重启后就对不上
private val legacyUsbDevicePath = Regex("dev_bus_usb_[0-9]{3}_[0-9]{3}")

fun normalizeUsbExclusiveDeviceKey(value: String?): String {
    val key = value?.trim()
        ?.takeIf { it.isNotBlank() && !it.equals(DEFAULT_USB_EXCLUSIVE_DEVICE_KEY, ignoreCase = true) }
        ?: return DEFAULT_USB_EXCLUSIVE_DEVICE_KEY
    // 设备选择按数值比较 VID 和 PID，保留不可解析的显式选择，避免意外切到自动模式
    val parts = key.split(':', limit = 4)
    if (parts.size != 4 || parts[0] != "usb" || parts[3].isBlank()) return key
    val vendor = parts[1].toIntOrNull() ?: return key
    val product = parts[2].toIntOrNull() ?: return key
    val label = if (legacyUsbDevicePath.matches(parts[3])) UNNAMED_USB_EXCLUSIVE_DEVICE_LABEL else parts[3]
    return "usb:$vendor:$product:$label"
}

fun normalizeUsbExclusiveForegroundBufferMs(value: Int): Int {
    return normalizeUsbExclusiveBufferMs(
        value = value,
        minBufferMs = MIN_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS,
        maxBufferMs = MAX_USB_EXCLUSIVE_FOREGROUND_BUFFER_MS
    )
}

fun normalizeUsbExclusiveBackgroundBufferMs(value: Int): Int {
    return normalizeUsbExclusiveBufferMs(
        value = value,
        minBufferMs = MIN_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS,
        maxBufferMs = MAX_USB_EXCLUSIVE_BACKGROUND_BUFFER_MS
    )
}

fun normalizeUsbExclusiveBufferMs(value: Int): Int {
    return normalizeUsbExclusiveForegroundBufferMs(value)
}

fun normalizeUsbExclusiveVolumeRiskThresholdDbfs(value: Int): Int {
    val clamped = value.coerceIn(
        MIN_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS,
        MAX_USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_DBFS
    )
    return (clamped / USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_STEP_DB) *
        USB_EXCLUSIVE_VOLUME_RISK_THRESHOLD_STEP_DB
}

private fun normalizeUsbExclusiveBufferMs(
    value: Int,
    minBufferMs: Int,
    maxBufferMs: Int
): Int {
    val clamped = value.coerceIn(minBufferMs, maxBufferMs)
    val rounded = (clamped / USB_EXCLUSIVE_BUFFER_STEP_MS) * USB_EXCLUSIVE_BUFFER_STEP_MS
    return rounded.coerceIn(minBufferMs, maxBufferMs)
}

private fun resolveSupportedValue(
    requested: Int,
    supportedValues: Collection<Int>,
    unsupportedFormatPolicy: UsbExclusiveUnsupportedFormatPolicy
): Int? {
    val candidates = supportedValues.asSequence()
        .filter { it > 0 }
        .distinct()
        .toList()
    if (requested in candidates) {
        return requested
    }
    if (unsupportedFormatPolicy == UsbExclusiveUnsupportedFormatPolicy.SYSTEM_FALLBACK) {
        return null
    }
    return candidates.nearestTo(requested)
}

private fun Collection<Int>.nearestTo(requested: Int): Int? {
    return minWithOrNull(
        compareBy<Int> { abs(it.toLong() - requested.toLong()) }
            .thenByDescending { it }
    )
}

private fun sampleRateFamily(sampleRateHz: Int): Int? {
    return when {
        sampleRateHz > 0 && sampleRateHz % 44_100 == 0 -> 44_100
        sampleRateHz > 0 && sampleRateHz % 48_000 == 0 -> 48_000
        else -> null
    }
}

private fun <T : Enum<T>> Iterable<T>.findStoredValue(
    value: String?,
    storageValue: (T) -> String
): T? {
    return value?.trim()?.let { candidate ->
        firstOrNull { preference ->
            storageValue(preference).equals(candidate, ignoreCase = true) ||
                preference.name.equals(candidate, ignoreCase = true)
        }
    }
}
