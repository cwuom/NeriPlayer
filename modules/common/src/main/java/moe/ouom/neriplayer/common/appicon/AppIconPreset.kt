package moe.ouom.neriplayer.common.appicon

import androidx.annotation.DrawableRes
import moe.ouom.neriplayer.common.R

/**
 * 内置的应用图标
 *
 * [id] 会写进偏好设置，也决定桌面入口的组件名，发布后不能改名或删除，否则选了它的用户会失去桌面入口
 *
 * @property launcherIconRes 自适应图标，[CLASSIC] 为 0，表示沿用清单里的应用图标
 * @property notificationIconRes 通知栏小图标，系统只取它的透明度
 */
enum class AppIconPreset(
    val id: String,
    @param:DrawableRes @field:DrawableRes val launcherIconRes: Int,
    @param:DrawableRes @field:DrawableRes val notificationIconRes: Int
) {
    CLASSIC("classic", 0, R.drawable.ic_notification_small),
    SAKURA("sakura", R.mipmap.ic_launcher_sakura, R.drawable.ic_notification_sakura),
    MINIMAL("minimal", R.mipmap.ic_launcher_minimal, R.drawable.ic_notification_minimal),
    WAVE("wave", R.mipmap.ic_launcher_wave, R.drawable.ic_notification_wave),
    RIBBON("ribbon", R.mipmap.ic_launcher_ribbon, R.drawable.ic_notification_ribbon),
    GOLD("gold", R.mipmap.ic_launcher_gold, R.drawable.ic_notification_gold),
    VINYL("vinyl", R.mipmap.ic_launcher_vinyl, R.drawable.ic_notification_vinyl),
    CASSETTE("cassette", R.mipmap.ic_launcher_cassette, R.drawable.ic_notification_cassette),
    INK("ink", R.mipmap.ic_launcher_ink, R.drawable.ic_notification_ink);

    companion object {
        fun fromId(id: String?): AppIconPreset = entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}
