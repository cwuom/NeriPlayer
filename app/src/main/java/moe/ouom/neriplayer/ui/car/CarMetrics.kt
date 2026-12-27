package moe.ouom.neriplayer.ui.car

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import moe.ouom.neriplayer.ui.bigscreen.component.BigSpace

/** 车机屏幕边上没有裁切，留白可以窄一些，省下来的地方给按钮 */
internal val CarSpace = BigSpace(edge = 20.dp, top = 6.dp, cardWidth = 136.dp, touch = true)

private const val LandscapeRatio = 1.2f

/** 排好以后宽高比要越过临界点这么多才换排法 */
private const val RatioSlack = 0.05f

/** 从正方形到 4:3 之间，按钮大小从竖着的算法慢慢过渡到横着的算法 */
private const val SquareRatio = 1f
private const val LandscapeSizeRatio = 4f / 3f
private const val LandscapeHeightDp = 420f
private const val LandscapeWidthDp = 640f
private const val PortraitWidthDp = 480f
private const val PortraitHeightDp = 640f
private const val LargeScreenDp = 720f
private const val MaxCanvasGrowth = 180f
private const val MaxFontScale = 1.2f

/** 宽屏把播放器固定在左边；方屏和竖屏放在下面 */
internal fun isWideCarScreen(widthPx: Int, heightPx: Int): Boolean = widthPx >= heightPx * LandscapeRatio

/**
 * 记住现在是哪种排法
 *
 * 拖动分屏或者车机的侧栏收放时，宽高比可能就停在临界点旁边，不记住的话播放器会在左边和下面来回跳
 */
internal class CarLayoutMemory {
    private var wide: Boolean? = null

    fun next(widthPx: Int, heightPx: Int): Boolean {
        val now = when (wide) {
            null -> isWideCarScreen(widthPx, heightPx)
            true -> widthPx >= heightPx * (LandscapeRatio - RatioSlack)
            false -> widthPx > heightPx * (LandscapeRatio + RatioSlack)
        }
        wide = now
        return now
    }
}

/**
 * 车机按屏幕的像素大小决定按钮和字多大，不看系统上报的密度
 *
 * 后装车机的密度大多是随便填的，同样大的屏幕按钮能差一倍。
 * 特别大的中控屏不一直放大，多出来的地方用来多显示内容。
 * 只看宽和高，不看播放器在哪边：窗口差一个像素，按钮也只差一点点
 */
internal fun carDensity(widthPx: Int, heightPx: Int, base: Density): Density {
    if (widthPx <= 0 || heightPx <= 0) return base
    val short = minOf(widthPx, heightPx) / base.density
    val growth = ((short - LargeScreenDp) * 0.5f).coerceIn(0f, MaxCanvasGrowth)
    val landscape = minOf(heightPx / (LandscapeHeightDp + growth), widthPx / (LandscapeWidthDp + growth))
    val upright = minOf(widthPx / (PortraitWidthDp + growth), heightPx / (PortraitHeightDp + growth))
    val toLandscape = (widthPx.toFloat() / heightPx - SquareRatio) / (LandscapeSizeRatio - SquareRatio)
    val density = lerp(upright, landscape, toLandscape.coerceIn(0f, 1f))
    return Density(density, base.fontScale.coerceIn(1f, MaxFontScale))
}
