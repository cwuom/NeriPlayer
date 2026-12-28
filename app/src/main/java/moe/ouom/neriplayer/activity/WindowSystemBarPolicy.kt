package moe.ouom.neriplayer.activity

import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import moe.ouom.neriplayer.util.platform.AppInterface

internal fun WindowInsetsControllerCompat.applyMainSystemBars(
    current: AppInterface,
    previous: AppInterface,
    hideTabletNavigationBar: Boolean
): Boolean {
    if (current == AppInterface.Tv) {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
        return true
    }
    // 平板隐藏导航栏时仍允许侧边返回，避免首滑只唤出系统栏
    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
    val navigation = WindowInsetsCompat.Type.navigationBars()
    if (previous == AppInterface.Tv) show(WindowInsetsCompat.Type.systemBars() and navigation.inv())
    if (hideTabletNavigationBar) hide(navigation) else show(navigation)
    return hideTabletNavigationBar
}

internal fun ComponentActivity.enableNeriEdgeToEdge() {
    // Activity 的默认 auto 样式会在配置变化后重新打开系统对比度遮罩
    WindowCompat.enableEdgeToEdge(window)
    window.applyNeriSystemBarTransparency()
    val isDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !isDark
        isAppearanceLightNavigationBars = !isDark
    }
}

@Suppress("DEPRECATION")
internal fun Window.applyNeriSystemBarTransparency() {
    // 弹窗只恢复栏背景，保留各自的布局、图标和键盘处理
    if (statusBarColor != Color.TRANSPARENT) statusBarColor = Color.TRANSPARENT
    if (navigationBarColor != Color.TRANSPARENT) navigationBarColor = Color.TRANSPARENT
    if (navigationBarDividerColor != Color.TRANSPARENT) navigationBarDividerColor = Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        if (isStatusBarContrastEnforced) isStatusBarContrastEnforced = false
        if (isNavigationBarContrastEnforced) isNavigationBarContrastEnforced = false
    }
}
