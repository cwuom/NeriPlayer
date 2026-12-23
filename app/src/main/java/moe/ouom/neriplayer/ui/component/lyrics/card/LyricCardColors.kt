package moe.ouom.neriplayer.ui.component.lyrics.card

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import kotlin.math.roundToInt

internal val DefaultCardSeed: Int = Color.rgb(74, 92, 138)
private const val PaletteColors = 24
private const val GreySaturation = 0.08f
private const val LightInkThreshold = 0.42
private val DarkInk = Color.rgb(29, 28, 33)

/** 图片里最能代表它的颜色：先要鲜明的，没有再退到柔和的和占比最大的。 */
internal fun lyricCardSeedColor(bitmap: Bitmap): Int {
    val palette = Palette.from(bitmap).maximumColorCount(PaletteColors).generate()
    val swatch = palette.vibrantSwatch ?: palette.darkVibrantSwatch ?: palette.lightVibrantSwatch
        ?: palette.mutedSwatch ?: palette.dominantSwatch
    return swatch?.rgb ?: DefaultCardSeed
}

/** 同一个色相换明暗。灰度图片不强加饱和度，否则会凭空变红。 */
internal fun Int.toned(lightness: Float, saturation: ClosedFloatingPointRange<Float>): Int {
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(this, it) }
    if (hsl[1] > GreySaturation) hsl[1] = hsl[1].coerceIn(saturation)
    hsl[2] = lightness
    return ColorUtils.HSLToColor(hsl)
}

/** 在 [background] 上看得清的文字颜色。 */
internal fun inkOn(background: Int): Int =
    if (ColorUtils.calculateLuminance(background) > LightInkThreshold) DarkInk else Color.WHITE

internal val Int.brightness: Float
    get() = (Color.red(this) * 0.299f + Color.green(this) * 0.587f + Color.blue(this) * 0.114f) / 255f

internal fun Int.withAlpha(alpha: Float): Int =
    ColorUtils.setAlphaComponent(this, (Color.alpha(this) * alpha).roundToInt().coerceIn(0, 255))

internal fun parseCardColor(hex: String?): Int? =
    hex?.toLongOrNull(16)?.takeIf { hex.length == 6 }?.let { (0xFF000000L or it).toInt() }
