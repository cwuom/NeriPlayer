package moe.ouom.neriplayer.core.player.debug

/**
 * 诊断报告里的系统路由摘要。停用 USB 音频转接时系统永远不会发布 DAC 输出，
 * 单独标出来，避免把它误读成还在等系统准备 USB 输出
 */
internal fun usbExclusiveSystemRouteSummary(
    usbExclusiveEnabled: Boolean,
    selectedUsbOutputAvailable: Boolean,
    systemUsbAudioRoutingAbsent: Boolean
): String = when {
    !usbExclusiveEnabled -> "DISABLED"
    selectedUsbOutputAvailable -> "SYSTEM_USB_AUDIO_ROUTE"
    systemUsbAudioRoutingAbsent -> "SYSTEM_USB_AUDIO_ROUTING_DISABLED"
    else -> "WAITING_FOR_USB_AUDIO_OUTPUT"
}
