package moe.ouom.neriplayer.core.player.usb.session

import android.content.Context
import moe.ouom.neriplayer.core.player.usb.sink.ResolvedUsbOutputFormat
import moe.ouom.neriplayer.core.player.usb.sink.UsbExclusiveOutputFormatResolver

internal class PlayerPcmOpenRequest(
    val context: Context,
    val inputSampleRate: Int,
    val inputChannelCount: Int,
    val inputEncoding: Int,
    val inputFormat: String,
    val preferredOutput: ResolvedUsbOutputFormat
) {
    val outputCandidates = UsbExclusiveOutputFormatResolver.openCandidates(preferredOutput)
    val candidateDescriptions = outputCandidates.mapTo(mutableSetOf(), ResolvedUsbOutputFormat::description)
}
