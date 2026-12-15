package moe.ouom.neriplayer.core.player.debug

import androidx.annotation.StringRes
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.usb.transport.usbExclusiveErrorCode
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveErrorCode

private const val DEFERRED_OPEN_PREFIX = "native_open_deferred:"
private const val REMAINING_SUFFIX = " remainingMs="

// 这些错误换个时间重试也不会自己消失，冷却只是在挡重复打开，不能当成"等 USB 稳定"
private val OPEN_FAILURE_CODES = setOf(
    UsbExclusiveErrorCode.NoSelectedDevice,
    UsbExclusiveErrorCode.NoCompatibleFormat,
    UsbExclusiveErrorCode.SampleRateUnsupported,
    UsbExclusiveErrorCode.BitDepthUnsupported,
    UsbExclusiveErrorCode.ChannelCountUnsupported,
    UsbExclusiveErrorCode.ClaimInterfaceFailed,
    UsbExclusiveErrorCode.SetAltFailed,
    UsbExclusiveErrorCode.SampleRateNegotiationFailed,
    UsbExclusiveErrorCode.AsyncFeedbackUnsupported,
    UsbExclusiveErrorCode.FeedbackEndpointInvalid,
    UsbExclusiveErrorCode.ImplicitFeedbackTopologyUnsupported,
    UsbExclusiveErrorCode.FeedbackQuirkRequired
)

/** `native_open_deferred:<cause> remainingMs=N` 里的 cause；不是打开冷却时返回 null */
internal fun usbExclusiveDeferredOpenCause(reason: String?): String? {
    val normalized = reason?.trim() ?: return null
    if (!normalized.startsWith(DEFERRED_OPEN_PREFIX)) return null
    return normalized.removePrefix(DEFERRED_OPEN_PREFIX)
        .substringBefore(REMAINING_SUFFIX)
        .trim()
        .takeIf { it.isNotEmpty() }
}

/**
 * 打开冷却包着的那次真实失败（认领接口、切换 alt、格式或反馈不兼容等）。
 * 路由抖动、关闭收尾、设备拔出之类的冷却返回 null，它们才是真的在等 USB 稳定
 */
internal fun usbExclusiveDeferredOpenFailure(reason: String?): String? {
    val cause = usbExclusiveDeferredOpenCause(reason) ?: return null
    return cause.takeIf { it.usbExclusiveErrorCode() in OPEN_FAILURE_CODES }
}

/**
 * 回退原因或原生错误里的真实打开失败：冷却包着的先解包，未包装的原始错误直接按错误码判断。
 * 冷却到期后原始错误还在，设置页不能因为冷却消失就退回"系统回退"
 */
internal fun usbExclusiveOpenFailure(reason: String?): String? {
    val normalized = reason?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (normalized.startsWith(DEFERRED_OPEN_PREFIX)) return usbExclusiveDeferredOpenFailure(normalized)
    return normalized.takeIf { it.usbExclusiveErrorCode() in OPEN_FAILURE_CODES }
}

/** native 失败后停播时给用户的提示，按真实原因挑文案，不再一律说"USB 传输暂不可用" */
@StringRes
internal fun usbExclusiveNativeFailureMessageResId(reason: String): Int {
    val cause = usbExclusiveDeferredOpenFailure(reason) ?: reason
    return when (cause.usbExclusiveErrorCode()) {
        UsbExclusiveErrorCode.PermissionDenied -> CoreCommonR.string.settings_usb_exclusive_issue_permission
        UsbExclusiveErrorCode.NoSelectedDevice,
        UsbExclusiveErrorCode.NoCompatibleFormat -> CoreCommonR.string.settings_usb_exclusive_issue_device
        UsbExclusiveErrorCode.SampleRateUnsupported -> CoreCommonR.string.settings_usb_exclusive_issue_sample_rate
        UsbExclusiveErrorCode.BitDepthUnsupported -> CoreCommonR.string.settings_usb_exclusive_issue_bit_depth
        else -> CoreCommonR.string.settings_usb_exclusive_issue_transport
    }
}
