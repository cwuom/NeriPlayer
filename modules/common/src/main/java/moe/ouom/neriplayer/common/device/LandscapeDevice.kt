package moe.ouom.neriplayer.common.device

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface

private const val LANDSCAPE_DEVICE_MINIMUM_ASPECT = 1.3f

/**
 * 屏幕是不是横着装的
 *
 * 很多第三方车机、掌机和盒子上报的界面类型是普通手机，短边又不到 600dp，
 * 按手机锁竖屏时只剩中间一条，所以改看屏幕不旋转时的形状。
 * 折叠机的方形外屏和内屏也可能略宽于高，不算在内
 */
fun isLandscapeDevice(rotation: Int, widthPx: Int, heightPx: Int): Boolean {
    val turned = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    val width = if (turned) heightPx else widthPx
    val height = if (turned) widthPx else heightPx
    return height > 0 && width >= height * LANDSCAPE_DEVICE_MINIMUM_ASPECT
}

/** 读不到屏幕时当作普通设备 */
fun Context.isLandscapeDevice(): Boolean = runCatching {
    val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    @Suppress("DEPRECATION")
    val size = Point().also(display::getRealSize)
    isLandscapeDevice(display.rotation, size.x, size.y)
}.getOrDefault(false)
