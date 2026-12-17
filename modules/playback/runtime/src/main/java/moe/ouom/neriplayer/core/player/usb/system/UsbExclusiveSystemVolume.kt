package moe.ouom.neriplayer.core.player.usb.system

import kotlin.math.pow
import kotlin.math.roundToLong
import moe.ouom.neriplayer.data.model.settings.usb.DEFAULT_USB_EXCLUSIVE_BIT_PERFECT

internal const val USB_EXCLUSIVE_SYSTEM_VOLUME_EXPONENT = 2.0

/** 比特完美跳过增益缩放，但仍响应系统和播放器的静音 */
internal fun usbExclusiveEffectiveNativeVolume(
    playerVolume: Float,
    systemVolumeFraction: Float,
    bitPerfect: Boolean = DEFAULT_USB_EXCLUSIVE_BIT_PERFECT
): Float {
    val playerGain = usbExclusiveVolumeFraction(playerVolume)
    if (playerGain == 0f || usbExclusiveVolumeFraction(systemVolumeFraction) == 0f) return 0f
    if (bitPerfect) return 1f
    return playerGain * usbExclusiveSystemVolumeGain(systemVolumeFraction)
}

internal fun usbExclusiveVolumeFraction(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

internal fun usbExclusiveSystemVolumeGain(volumeFraction: Float): Float {
    val normalized = usbExclusiveVolumeFraction(volumeFraction)
    return normalized.toDouble()
        .pow(USB_EXCLUSIVE_SYSTEM_VOLUME_EXPONENT)
        .toFloat()
        .coerceIn(0f, 1f)
}

internal fun usbExclusiveFloatSampleForNativePipeline(sample: Float): Float {
    return if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
}

/**
 * 按 2^(n-1) 缩放并取最近整数，与解码器 int→float 的约定一致：
 * 整数源解出的浮点样本能逐位还原，按 32767/8388607 缩放或截断会让响亮样本差 1 LSB
 */
internal fun usbExclusiveFloatToPcmInt(sample: Float, bits: Int): Int {
    val fullScale = 1L shl (bits - 1)
    val normalized = usbExclusiveFloatSampleForNativePipeline(sample).toDouble()
    return (normalized * fullScale.toDouble()).roundToLong()
        .coerceIn(-fullScale, fullScale - 1)
        .toInt()
}
