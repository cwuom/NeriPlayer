package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import moe.ouom.neriplayer.core.player.service.lyrics.resolveLiveUpdateAccentColor

private const val GREY_SATURATION = 0.08f
private const val BODY_LIGHTNESS = 0.4f
private const val LIGHTNESS_STEP = 0.01f
private const val LIGHT_GLASS_LIGHTNESS = 0.93f
private const val LIGHT_GLASS_INK_LIGHTNESS = 0.1f
private const val LIGHT_GLASS_ALPHA = 0x94
private const val DARK_GLASS_ALPHA = 0xAE
private const val MIN_TEXT_CONTRAST = 4.5
private const val NEUTRAL_HANDLE = 0xFFB8B8B8.toInt()
private val BODY_SATURATION = 0.32f..0.68f
private val LIGHT_GLASS_SATURATION = 0.5f..0.9f

internal enum class SideIslandMaterial { Solid, LightGlass, DarkGlass }

internal data class SideIslandColors(
    val body: Int,
    val content: Int,
    val rimCorner: Int,
    val rimSide: Int,
    val hairline: Int,
    val handle: Int
)

internal fun sideIslandColors(coverColor: Int?, material: SideIslandMaterial): SideIslandColors {
    val cover = coverColor ?: Color.BLACK
    val handle = coverColor?.let(::resolveLiveUpdateAccentColor) ?: NEUTRAL_HANDLE
    return when (material) {
        SideIslandMaterial.Solid -> SideIslandColors(
            body = if (coverColor == null) Color.BLACK else readableBody(cover, alpha = 0xFF),
            content = Color.WHITE,
            rimCorner = white(0x33),
            rimSide = white(0x33),
            hairline = Color.TRANSPARENT,
            handle = handle
        )
        SideIslandMaterial.LightGlass -> SideIslandColors(
            body = ColorUtils.setAlphaComponent(
                cover.toned(LIGHT_GLASS_LIGHTNESS, LIGHT_GLASS_SATURATION),
                LIGHT_GLASS_ALPHA
            ),
            content = cover.toned(LIGHT_GLASS_INK_LIGHTNESS, BODY_SATURATION),
            rimCorner = white(0xFF),
            rimSide = white(0x66),
            hairline = Color.argb(0x1F, 0, 0, 0),
            handle = handle
        )
        SideIslandMaterial.DarkGlass -> SideIslandColors(
            body = readableBody(cover, alpha = DARK_GLASS_ALPHA),
            content = Color.WHITE,
            rimCorner = white(0xC0),
            rimSide = white(0x1F),
            hairline = Color.TRANSPARENT,
            handle = handle
        )
    }
}

internal fun blendSideIslandColors(from: SideIslandColors, to: SideIslandColors, fraction: Float): SideIslandColors {
    fun blend(select: (SideIslandColors) -> Int) = ColorUtils.blendARGB(select(from), select(to), fraction)
    return SideIslandColors(
        body = blend { it.body },
        content = blend { it.content },
        rimCorner = blend { it.rimCorner },
        rimSide = blend { it.rimSide },
        hairline = blend { it.hairline },
        handle = blend { it.handle }
    )
}

/** 小岛后面是什么画面无法得知，半透明时按最不利的白色背景压暗，保证白字始终看得清 */
private fun readableBody(cover: Int, alpha: Int): Int {
    var lightness = BODY_LIGHTNESS
    while (lightness > 0f) {
        val body = ColorUtils.setAlphaComponent(cover.toned(lightness, BODY_SATURATION), alpha)
        val worstCase = ColorUtils.compositeColors(body, Color.WHITE)
        if (ColorUtils.calculateContrast(Color.WHITE, worstCase) >= MIN_TEXT_CONTRAST) return body
        lightness -= LIGHTNESS_STEP
    }
    return ColorUtils.setAlphaComponent(Color.BLACK, alpha)
}

private fun Int.toned(lightness: Float, saturation: ClosedFloatingPointRange<Float>): Int {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(this, hsl)
    if (hsl[1] > GREY_SATURATION) hsl[1] = hsl[1].coerceIn(saturation)
    hsl[2] = lightness
    return ColorUtils.HSLToColor(hsl)
}

private fun white(alpha: Int): Int = ColorUtils.setAlphaComponent(Color.WHITE, alpha)
