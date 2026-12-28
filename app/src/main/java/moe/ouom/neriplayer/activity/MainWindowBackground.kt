package moe.ouom.neriplayer.activity

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Window
import android.view.WindowInsetsController
import androidx.core.graphics.toColorInt

/** 每个窗口只装一次，之后只改颜色；单独成类是为了不误改主题里共用的背景 */
private class MainWindowColor(color: Int) : ColorDrawable(color)

/** 窗口底色跟随主题，系统栏保持透明且不叠加系统对比度遮罩，浅色模式下手势条才能沉浸 */
internal fun Window.applyMainWindowBackground(isDark: Boolean) {
    val bgColor = if (isDark) "#121212".toColorInt() else Color.WHITE
    val installed = decorView.background as? MainWindowColor
    // 换背景对象会让系统重新布置整个窗口，播放页每次开合都会走到这里，部分手机会跟着黑一下
    if (installed != null) installed.color = bgColor else setBackgroundDrawable(MainWindowColor(bgColor))
    applyNeriSystemBarTransparency()
}

internal fun Window.applyMainWindowCaptionAppearance(useLightSystemBarIcons: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        val mask = WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND or
            WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS
        val appearance = WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND or
            (if (useLightSystemBarIcons) 0 else WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS)
        insetsController?.setSystemBarsAppearance(appearance, mask)
    }
}
