package moe.ouom.neriplayer.widget

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.DrawableRes
import androidx.annotation.LayoutRes
import androidx.annotation.VisibleForTesting
import moe.ouom.neriplayer.R

private const val HONOR = "honor"

internal fun isHonorPlaybackWidgetHost(manufacturer: String?, brand: String?): Boolean =
    listOf(manufacturer, brand).any { value ->
        value?.trim()?.equals(HONOR, ignoreCase = true) == true
    }

/**
 * 荣耀桌面放下 4x2 播放器后直接显示"无法添加小部件"，原生桌面正常，但拿不到桌面日志。
 * 荣耀上先退回 Android 12 之前就有的 RemoteViews 写法：只发一份 RemoteViews，
 * 不按尺寸或横竖屏拆分，也不用 LayoutParams、setAlpha、setColorStateList。
 * 之后荣耀 X20（Magic UI 6.1，Android 12）仍然报同样的错，所以 Android 12 及以下再换成只含基础控件的布局。
 */
internal object PlaybackWidgetHostCompat {
    @Volatile
    private var honorHostOverride: Boolean? = null

    val usesSingleRemoteViews: Boolean
        get() = honorHostOverride ?: isHonorPlaybackWidgetHost(Build.MANUFACTURER, Build.BRAND)

    val usesBasicViews: Boolean
        get() = usesSingleRemoteViews && Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2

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

/** 4x2 播放器在当前桌面上该用的布局。 */
@LayoutRes
internal fun fullPlaybackWidgetLayoutRes(expanded: Boolean): Int = when {
    PlaybackWidgetHostCompat.usesBasicViews ->
        if (expanded) R.layout.widget_playback_4x2_expanded_basic else R.layout.widget_playback_4x2_basic
    expanded -> R.layout.widget_playback_4x2_expanded
    else -> R.layout.widget_playback_4x2
}

/** 染色后当背景的圆角矩形。基础布局用固定圆角的那张，不让桌面去读系统圆角。 */
@DrawableRes
internal fun playbackWidgetTintedBackgroundRes(): Int =
    if (PlaybackWidgetHostCompat.usesBasicViews) R.drawable.widget_playback_background else R.drawable.widget_playback_clip

/** 基础布局里进度条是 ImageView，已播时间是普通 TextView。 */
internal fun isBasicPlaybackWidgetLayout(@LayoutRes layoutRes: Int): Boolean =
    layoutRes == R.layout.widget_playback_4x2_basic || layoutRes == R.layout.widget_playback_4x2_expanded_basic
