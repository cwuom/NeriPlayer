package moe.ouom.neriplayer.widget

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.VisibleForTesting

private const val HONOR = "honor"

internal fun isHonorPlaybackWidgetHost(manufacturer: String?, brand: String?): Boolean =
    listOf(manufacturer, brand).any { value ->
        value?.trim()?.equals(HONOR, ignoreCase = true) == true
    }

/**
 * 荣耀桌面放下 4x2 播放器后直接显示"无法添加小部件"，原生桌面正常，但拿不到桌面日志。
 * 荣耀上先退回 Android 12 之前就有的 RemoteViews 写法：只发一份 RemoteViews，
 * 不按尺寸或横竖屏拆分，也不用 LayoutParams、setAlpha、setColorStateList。
 */
internal object PlaybackWidgetHostCompat {
    @Volatile
    private var honorHostOverride: Boolean? = null

    val usesSingleRemoteViews: Boolean
        get() = honorHostOverride ?: isHonorPlaybackWidgetHost(Build.MANUFACTURER, Build.BRAND)

    @VisibleForTesting
    internal fun replaceHonorHostForTest(replacement: Boolean?): Boolean? = synchronized(this) {
        val previous = honorHostOverride
        honorHostOverride = replacement
        previous
    }
}

/** Android 12 新增的 RemoteViews 能力都要经过这里，荣耀兼容模式才能统一关掉。 */
@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
internal fun usesResponsivePlaybackWidgetRemoteViews(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !PlaybackWidgetHostCompat.usesSingleRemoteViews
