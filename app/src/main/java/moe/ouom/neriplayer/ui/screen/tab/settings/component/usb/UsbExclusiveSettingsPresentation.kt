package moe.ouom.neriplayer.ui.screen.tab.settings.component.usb

import moe.ouom.neriplayer.core.player.audio.icon

import android.media.AudioFormat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveDiagnosticsSnapshot
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState
import moe.ouom.neriplayer.data.model.playback.usb.UsbHardwareVolumeStatus
import java.util.Locale

@androidx.annotation.StringRes
internal fun usbVolumeIssue(path: String, status: UsbHardwareVolumeStatus): Int? {
    if (path != UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB) return null
    return when (status) {
        UsbHardwareVolumeStatus.RECONNECT -> CoreCommonR.string.settings_usb_exclusive_volume_reconnect
        UsbHardwareVolumeStatus.RETRY -> CoreCommonR.string.settings_usb_exclusive_volume_failed
        UsbHardwareVolumeStatus.ACTIVE, UsbHardwareVolumeStatus.FIXED -> null
    }
}

@Composable
internal fun resolveUsbStatus(
    enabled: Boolean,
    snapshot: UsbExclusiveDiagnosticsSnapshot,
    nativeState: UsbExclusiveNativeState
): UsbStatusPresentation {
    val colorScheme = MaterialTheme.colorScheme
    val volumeIssue = usbVolumeIssue(snapshot.effectivePath, snapshot.hardwareVolumeStatus)
    val waitingReason = snapshot.fallbackReason
        ?: snapshot.nativeExclusiveError
        ?: snapshot.nativeExclusiveRuntime
    val openGate = usbOpenGatePresentation(
        waitingReason = waitingReason,
        liveGateReason = snapshot.nativeOpenGateReason,
        openFailureCause = snapshot.nativeOpenFailureCause
    )
    return when {
        !enabled -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_disabled),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_disabled_desc),
            icon = Icons.Outlined.Info,
            color = colorScheme.onSurfaceVariant
        )
        volumeIssue != null -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_error),
            description = stringResource(volumeIssue),
            icon = Icons.Outlined.ErrorOutline,
            color = colorScheme.error
        )
        !snapshot.usbHostScanComplete -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_waiting),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_scan_incomplete),
            icon = Icons.Outlined.Usb,
            color = colorScheme.onSurfaceVariant
        )
        snapshot.usbHostDevices.none { it.hasAudioStreamingInterface } -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_no_device),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_no_device_desc),
            icon = Icons.Outlined.Usb,
            color = colorScheme.onSurfaceVariant
        )
        snapshot.selectedUsbHostDevice == null -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_choose_device),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_select_device_desc),
            icon = Icons.Outlined.Usb,
            color = colorScheme.onSurfaceVariant
        )
        !snapshot.hasUsbPermission -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_permission),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_permission_desc),
            icon = Icons.Outlined.ErrorOutline,
            color = colorScheme.error
        )
        enabled && snapshot.fallbackReason.containsUsbExclusivePendingIdle() ->
            UsbStatusPresentation(
                title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_system_fallback),
                description = stringResource(CoreCommonR.string.settings_usb_exclusive_issue_pending_idle),
                icon = Icons.Outlined.HourglassTop,
                color = colorScheme.tertiary
            )
        enabled && openGate == UsbOpenGatePresentation.Waiting -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_waiting),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_issue_cooldown),
            icon = Icons.Outlined.HourglassTop,
            color = colorScheme.tertiary
        )
        nativeState.transitioning -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_transitioning),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_transitioning_desc),
            icon = Icons.Outlined.HourglassTop,
            color = colorScheme.tertiary
        )
        snapshot.nativeExclusiveStreaming && snapshot.nativeExclusiveSource == "player_pcm" ->
            UsbStatusPresentation(
                title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_streaming),
                description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_streaming_desc),
                icon = Icons.Outlined.CheckCircle,
                color = colorScheme.primary
            )
        snapshot.nativeExclusiveStreaming -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_test_tone),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_test_tone_desc),
            icon = Icons.Outlined.GraphicEq,
            color = colorScheme.tertiary
        )
        enabled && openGate == UsbOpenGatePresentation.Failed -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_error),
            description = usbExclusiveIssueLabel(snapshot.nativeOpenFailureCause),
            icon = Icons.Outlined.ErrorOutline,
            color = colorScheme.error
        )
        enabled && openGate == UsbOpenGatePresentation.Expired && nativeState.available ->
            UsbStatusPresentation(
                title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_ready),
                description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_ready_desc),
                icon = Icons.Outlined.Memory,
                color = colorScheme.secondary
            )
        enabled &&
            snapshot.effectivePath == UsbExclusiveAudioPathState.EFFECTIVE_SYSTEM &&
            (
                snapshot.sinkPlaying ||
                    (!snapshot.fallbackReason.isNullOrBlank() && snapshot.fallbackReason != "none")
                ) ->
            UsbStatusPresentation(
                title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_system_fallback),
                description = snapshot.fallbackReason
                    ?.takeUnless { it.isBlank() || it == "none" }
                    ?.let { usbExclusiveIssueLabel(it) }
                    ?: stringResource(CoreCommonR.string.settings_usb_exclusive_status_system_fallback_desc),
                icon = Icons.Outlined.HourglassTop,
                color = colorScheme.tertiary
            )
        !snapshot.nativeExclusiveError.isNullOrBlank() && snapshot.nativeExclusiveError != "none" ->
            UsbStatusPresentation(
                title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_error),
                description = usbExclusiveIssueLabel(snapshot.nativeExclusiveError),
                icon = Icons.Outlined.ErrorOutline,
                color = colorScheme.error
            )
        nativeState.available -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_ready),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_ready_desc),
            icon = Icons.Outlined.Memory,
            color = colorScheme.secondary
        )
        else -> UsbStatusPresentation(
            title = stringResource(CoreCommonR.string.settings_usb_exclusive_status_unavailable),
            description = stringResource(CoreCommonR.string.settings_usb_exclusive_status_unavailable_desc),
            icon = Icons.Outlined.ErrorOutline,
            color = colorScheme.error
        )
    }
}

@Composable
internal fun nativeSourceLabel(source: String): String {
    return when (source) {
        "player_pcm" -> stringResource(CoreCommonR.string.settings_usb_exclusive_source_player)
        "tone" -> stringResource(CoreCommonR.string.settings_usb_exclusive_source_tone)
        else -> stringResource(CoreCommonR.string.settings_usb_exclusive_source_idle)
    }
}

@Composable
internal fun usbExclusiveIssueLabel(reason: String?): String {
    val normalized = reason?.trim()
        ?.takeUnless { it.isBlank() || it == "none" }
        ?: return stringResource(CoreCommonR.string.settings_usb_exclusive_error_none)
    return when {
        normalized.contains("sample_rate_readback_mismatch") ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_clock)
        normalized.startsWith("sample_rate_unsupported") ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_sample_rate)
        normalized.startsWith("bit_depth_unsupported") ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_bit_depth)
        normalized.containsUsbExclusivePendingIdle() ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_pending_idle)
        normalized.startsWith("native_open_deferred") ||
            normalized.startsWith("native_reopen_cooling_down") ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_cooldown)
        normalized.contains("permission", ignoreCase = true) ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_permission)
        normalized.contains("transport", ignoreCase = true) ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_transport)
        normalized.contains("usb_exclusive_disabled", ignoreCase = true) ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_error_none)
        normalized.contains("no permitted", ignoreCase = true) ||
            normalized.startsWith("no_selected", ignoreCase = true) ||
            normalized.contains("no_compatible", ignoreCase = true) ->
            stringResource(CoreCommonR.string.settings_usb_exclusive_issue_device)
        else -> stringResource(CoreCommonR.string.settings_usb_exclusive_issue_generic)
    }
}

private fun String?.containsUsbExclusivePendingIdle(): Boolean {
    return this?.contains("pending_idle", ignoreCase = true) == true
}

private fun isUsbExclusiveWaitingReason(reason: String?): Boolean {
    val normalized = reason?.trim()?.takeUnless { it.isBlank() || it == "none" } ?: return false
    return normalized.startsWith("native_open_deferred") ||
        normalized.startsWith("native_reopen_cooling_down")
}

internal enum class UsbOpenGatePresentation { None, Waiting, Failed, Expired }

/**
 * 路径状态里的冷却字符串不会随冷却到期而清掉，直接拿它判断会一直显示"等待 USB 稳定"。
 * 冷却包着真实的打开失败时如实显示失败；只有冷却仍在生效时才算等待，过期后等下次播放重试
 */
internal fun usbOpenGatePresentation(
    waitingReason: String?,
    liveGateReason: String?,
    openFailureCause: String?
): UsbOpenGatePresentation = when {
    !openFailureCause.isNullOrBlank() -> UsbOpenGatePresentation.Failed
    !isUsbExclusiveWaitingReason(waitingReason) -> UsbOpenGatePresentation.None
    liveGateReason != null -> UsbOpenGatePresentation.Waiting
    else -> UsbOpenGatePresentation.Expired
}

internal fun Int.formatSampleRate(): String {
    if (this <= 0) return "0 Hz"
    if (this < 1_000) return "$this Hz"
    if (this % 1_000 == 0) return "${this / 1_000} kHz"
    // 亚 kHz 部分不能整百截断: 22050/11025 这类速率的余数是 50/25,
    // 原来的 (this % 1_000) / 100 会把它们显示成 22.0 kHz / 11.0 kHz
    val khz = String.format(Locale.US, "%.3f", this / 1_000.0)
        .trimEnd('0')
        .trimEnd('.')
    return "$khz kHz"
}

internal fun Int.audioEncodingLabel(): String {
    return when (this) {
        AudioFormat.ENCODING_PCM_8BIT -> "PCM 8-bit"
        AudioFormat.ENCODING_PCM_16BIT -> "PCM 16-bit"
        AudioFormat.ENCODING_PCM_FLOAT -> "PCM Float"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24-bit"
        AudioFormat.ENCODING_PCM_32BIT -> "PCM 32-bit"
        else -> "encoding=$this"
    }
}

internal sealed interface UsbBitPerfectStatus {
    data object Off : UsbBitPerfectStatus
    data object FormatMatched : UsbBitPerfectStatus
    data object Unverified : UsbBitPerfectStatus
    data class FloatConverted(val outputBits: Int) : UsbBitPerfectStatus
    data class Resampled(val inputRate: Int, val outputRate: Int) : UsbBitPerfectStatus
    data class Truncated(val inputBits: Int, val outputBits: Int) : UsbBitPerfectStatus
    data class ChannelsMapped(val inputChannels: Int, val outputChannels: Int) : UsbBitPerfectStatus
}

/** 播放器只知道解码后的 PCM，格式匹配不能证明上游没有处理过音频 */
internal fun resolveUsbBitPerfectStatus(
    bitPerfect: Boolean,
    inputFormat: String,
    outputFormat: String,
    runtimeReport: String = ""
): UsbBitPerfectStatus? {
    val outputRate = outputFormat.positiveField("rate") ?: return null
    if (!bitPerfect) return UsbBitPerfectStatus.Off
    val inputRate = inputFormat.positiveField("sampleRate") ?: return null
    if (inputRate != outputRate) return UsbBitPerfectStatus.Resampled(inputRate, outputRate)
    val inputChannels = inputFormat.positiveField("channels") ?: return UsbBitPerfectStatus.Unverified
    val outputChannels = outputFormat.positiveField("channels") ?: return UsbBitPerfectStatus.Unverified
    if (inputChannels != outputChannels) {
        return UsbBitPerfectStatus.ChannelsMapped(inputChannels, outputChannels)
    }
    val outputBits = outputFormat.positiveField("bits") ?: return UsbBitPerfectStatus.Unverified
    val encoding = inputFormat.positiveField("encoding") ?: return UsbBitPerfectStatus.Unverified
    if (encoding == AudioFormat.ENCODING_PCM_FLOAT) return UsbBitPerfectStatus.FloatConverted(outputBits)
    val inputBits = encoding.integerPcmBits() ?: return UsbBitPerfectStatus.Unverified
    if (outputBits < inputBits) return UsbBitPerfectStatus.Truncated(inputBits, outputBits)
    if (inputFormat.valueAfter("mime") != "audio/raw") return UsbBitPerfectStatus.Unverified
    val subslot = outputFormat.positiveField("subslot") ?: return UsbBitPerfectStatus.Unverified
    return if (runtimeReport.confirmsOutput(outputRate, outputChannels, outputBits, subslot)) {
        UsbBitPerfectStatus.FormatMatched
    } else {
        UsbBitPerfectStatus.Unverified
    }
}

private fun String.positiveField(key: String) = valueAfter(key)?.toIntOrNull()?.takeIf { it > 0 }

private val verifiedRateControls = setOf(
    "set_cur_verified", "set_cur_verified_after_settle", "fixed_get_cur_verified", "read_only_get_cur_verified"
)

internal fun UsbExclusiveNativeState.confirmableRuntimeReport(): String =
    if (opened && streaming && !transitioning && lastError.isNullOrEmpty() && runtimeReportValid != false) {
        runtimeReport
    } else {
        ""
    }

private val outputReportField = Regex("""(?:^|\s)(\w+)=(\S+)""")

private fun String.confirmsOutput(rate: Int, channels: Int, bits: Int, subslot: Int): Boolean {
    if (isBlank() || subslot !in 1..4 || bits > subslot * 8) return false
    val fields = mutableMapOf<String, String>()
    for (match in outputReportField.findAll(this)) {
        if (fields.put(match.groupValues[1], match.groupValues[2]) != null) return false
    }
    return fields.confirmsStreaming() && fields["rateControl"] in verifiedRateControls &&
        fields["negotiatedRate"]?.toIntOrNull() == rate && fields["sampleRate"]?.toIntOrNull() == rate &&
        fields["channels"]?.toIntOrNull() == channels && fields["bits"]?.toIntOrNull() == bits &&
        fields["subslotBytes"]?.toIntOrNull() == subslot
}

private fun Map<String, String>.confirmsStreaming() =
    get("source") == "player_pcm" && get("bitPerfect") == "true" && get("running") == "true" &&
        get("deviceOnline") == "true" && get("transportFailed") == "false" && get("lastError") == "none"

@Composable
internal fun usbBitPerfectStatusLabel(status: UsbBitPerfectStatus): String = when (status) {
    UsbBitPerfectStatus.Off -> stringResource(CoreCommonR.string.settings_usb_exclusive_bit_perfect_status_off)
    UsbBitPerfectStatus.FormatMatched -> stringResource(CoreCommonR.string.settings_usb_exclusive_bit_perfect_status_matched)
    UsbBitPerfectStatus.Unverified -> stringResource(CoreCommonR.string.settings_usb_exclusive_bit_perfect_status_unverified)
    is UsbBitPerfectStatus.FloatConverted -> stringResource(
        CoreCommonR.string.settings_usb_exclusive_bit_perfect_status_float, status.outputBits
    )
    is UsbBitPerfectStatus.Resampled -> stringResource(
        CoreCommonR.string.settings_usb_exclusive_bit_perfect_status_resampled,
        status.inputRate.formatSampleRate(),
        status.outputRate.formatSampleRate()
    )
    is UsbBitPerfectStatus.Truncated -> stringResource(
        CoreCommonR.string.settings_usb_exclusive_bit_perfect_status_truncated,
        status.inputBits,
        status.outputBits
    )
    is UsbBitPerfectStatus.ChannelsMapped -> stringResource(
        CoreCommonR.string.settings_usb_exclusive_bit_perfect_status_channels,
        status.inputChannels,
        status.outputChannels
    )
}

private fun Int.integerPcmBits(): Int? = when (this) {
    AudioFormat.ENCODING_PCM_8BIT -> 8
    AudioFormat.ENCODING_PCM_16BIT -> 16
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
    AudioFormat.ENCODING_PCM_32BIT -> 32
    else -> null
}

internal fun String.valueAfter(key: String): String? {
    val regex = Regex("(?:^|\\s)${Regex.escape(key)}=([^\\s]+)")
    return regex.find(this)?.groupValues?.getOrNull(1)
}

internal data class UsbStatusPresentation(
    val title: String,
    val description: String,
    val icon: ImageVector,
    val color: Color
)
