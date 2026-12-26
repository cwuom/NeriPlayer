package moe.ouom.neriplayer.ui.car

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.bigscreen.component.BigSpace

/** 车机屏幕边上没有裁切，留白可以窄一些，省下来的地方给按钮 */
internal val CarSpace = BigSpace(edge = 20.dp, top = 6.dp, cardWidth = 136.dp, touch = true)

private const val LandscapeRatio = 1.2f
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
 * 车机按屏幕的像素大小决定按钮和字多大，不看系统上报的密度
 *
 * 后装车机的密度大多是随便填的，同样大的屏幕按钮能差一倍。
 * 特别大的中控屏不一直放大，多出来的地方用来多显示内容
 */
internal fun carDensity(widthPx: Int, heightPx: Int, base: Density): Density {
    if (widthPx <= 0 || heightPx <= 0) return base
    val short = minOf(widthPx, heightPx) / base.density
    val growth = ((short - LargeScreenDp) * 0.5f).coerceIn(0f, MaxCanvasGrowth)
    val density = if (isWideCarScreen(widthPx, heightPx)) {
        minOf(heightPx / (LandscapeHeightDp + growth), widthPx / (LandscapeWidthDp + growth))
    } else {
        minOf(widthPx / (PortraitWidthDp + growth), heightPx / (PortraitHeightDp + growth))
    }
    return Density(density, base.fontScale.coerceIn(1f, MaxFontScale))
}
