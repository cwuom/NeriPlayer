package moe.ouom.neriplayer.core.appicon

import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import moe.ouom.neriplayer.activity.AppHostActivity
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.appicon.AppIconArtwork
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.logging.NPLogger

/** 桌面入口只能用安装包里的图标，自选图片改用固定快捷方式放到桌面 */
internal object CustomIconShortcut {
    private const val TAG = "CustomIconShortcut"
    private const val SHORTCUT_ID = "custom_app_icon"
    private const val ICON_PX = 432

    /** 系统不会交还快捷方式的图标，靠它记住用的是哪张图片或者哪个内置图标 */
    private const val EXTRA_ICON = "icon"

    fun isSupported(context: Context): Boolean = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    /** 向桌面请求添加，是否放置由用户在系统弹窗里决定 */
    fun requestPin(context: Context, selection: AppIconSelection): Boolean {
        val shortcut = build(context, selection) ?: return false
        return try {
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        } catch (error: IllegalStateException) {
            NPLogger.w(TAG, "Pin shortcut rejected", error)
            false
        }
    }

    /** 让已经固定的快捷方式跟上当前选择。换回内置图标时也要更新，不然桌面上会一直留着那张照片 */
    fun update(context: Context, selection: AppIconSelection) {
        try {
            val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .firstOrNull { it.id == SHORTCUT_ID }
            if (pinned == null || pinned.extras?.getString(EXTRA_ICON) == selection.shortcutIconId) return
            val shortcut = build(context, selection) ?: return
            ShortcutManagerCompat.updateShortcuts(context, listOf(shortcut))
        } catch (error: RuntimeException) {
            NPLogger.w(TAG, "Pinned shortcut icon update failed", error)
        }
    }

    private val AppIconSelection.shortcutIconId: String get() = activeCustomImage?.name ?: preset.id

    private fun build(context: Context, selection: AppIconSelection): ShortcutInfoCompat? {
        val bitmap = AppIconArtwork.squareBitmap(context, ICON_PX, bleed = true, selection = selection) ?: return null
        return ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
            .setShortLabel(context.getString(CoreCommonR.string.app_name))
            .setIcon(IconCompat.createWithAdaptiveBitmap(bitmap))
            .setExtras(PersistableBundle().apply { putString(EXTRA_ICON, selection.shortcutIconId) })
            .setIntent(
                Intent(context, AppHostActivity::class.java)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
            )
            .build()
    }
}
