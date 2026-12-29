package moe.ouom.neriplayer.platform.recognition.fingerprint

private const val LN2_HIGH = 6.9313812256e-01f
private const val LN2_LOW = 9.0580006145e-06f
private const val SERIES_1 = 6.6666662693e-01f
private const val SERIES_2 = 4.0000972152e-01f
private const val SERIES_3 = 2.8498786688e-01f
private const val SERIES_4 = 2.4279078841e-01f
private const val SQRT_HALF_BITS = 0x3f3504f3
private const val ONE_BITS = 0x3f800000

/**
 * 单精度自然对数，照 musl 的 `logf` 逐步计算；[value] 必须是正的规格化数。
 *
 * 指纹里直接存着这个数，换成 `kotlin.math.ln` 末位会不同，谱峰的高低次序也可能跟着变。
 */
internal fun naturalLog(value: Float): Float {
    val shifted = value.toRawBits() + (ONE_BITS - SQRT_HALF_BITS)
    val exponent = ((shifted ushr 23) - 127).toFloat()
    val fraction = Float.fromBits((shifted and 0x007fffff) + SQRT_HALF_BITS) - 1f
    val s = fraction / (2f + fraction)
    val z = s * s
    val w = z * z
    val odd = z * (SERIES_1 + w * SERIES_3)
    val even = w * (SERIES_2 + w * SERIES_4)
    val half = 0.5f * fraction * fraction
    return s * (half + (odd + even)) + exponent * LN2_LOW - half + fraction + exponent * LN2_HIGH
}
