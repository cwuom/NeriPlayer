package moe.ouom.neriplayer.core.player.usb.session

import android.content.Context
import moe.ouom.neriplayer.core.player.usb.sink.ResolvedUsbOutputFormat
import moe.ouom.neriplayer.core.player.usb.sink.UsbExclusiveOutputFormatResolver
import moe.ouom.neriplayer.core.player.usb.sink.UsbOutputFormatResolution

internal class PlayerPcmOpenRequest private constructor(
    val context: Context,
    val inputSampleRate: Int,
    val inputChannelCount: Int,
    val inputEncoding: Int,
    val inputFormat: String,
    val preferredOutput: ResolvedUsbOutputFormat,
    val device: UsbSessionDevice
) {
    val outputCandidates = UsbExclusiveOutputFormatResolver.openCandidates(preferredOutput)
    val candidateDescriptions = outputCandidates.mapTo(mutableSetOf(), ResolvedUsbOutputFormat::description)

    fun freshOpenReason(active: UsbSessionDevice?, gateReason: String?): String? =
        if (active != null && active != device) "usb_device_changed" else gateReason

    companion object {
        fun create(
            context: Context,
            inputSampleRate: Int,
            inputChannelCount: Int,
            inputEncoding: Int,
            inputFormat: String,
            resolution: UsbOutputFormatResolution
        ): PlayerPcmOpenRequest? {
            val output = resolution.format ?: return null
            val device = resolution.device ?: return null
            return PlayerPcmOpenRequest(
                context, inputSampleRate, inputChannelCount, inputEncoding, inputFormat, output, device
            )
        }
    }
}
