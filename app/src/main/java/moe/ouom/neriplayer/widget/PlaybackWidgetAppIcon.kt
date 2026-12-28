package moe.ouom.neriplayer.widget

import android.content.Context
import android.graphics.Bitmap
import android.widget.RemoteViews
import androidx.annotation.IdRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.toBitmap
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.appicon.AppIconArtwork
import moe.ouom.neriplayer.common.appicon.AppIconStore

private const val BACKDROP_PX = 512
private const val CUSTOM_ARTWORK_PX = 192

/** 2x2 小组件没有封面时，用应用图标铺底 */
internal fun playbackWidgetAppIconBackdrop(context: Context): Bitmap {
    val selection = AppIconStore.current(context)
    val chosen = if (selection.isClassic) null else {
        AppIconArtwork.squareBitmap(context, BACKDROP_PX, selection = selection)
    }
    return chosen ?: requireNotNull(AppCompatResources.getDrawable(context, R.drawable.ic_neriplayer_round))
        .toBitmap(BACKDROP_PX, BACKDROP_PX)
}

/** 没有封面时在封面位置显示应用图标，内置图标只传资源编号，不占 RemoteViews 的位图额度 */
internal fun RemoteViews.setAppIconArtwork(context: Context, @IdRes viewId: Int) {
    val selection = AppIconStore.current(context)
    val custom = selection.activeCustomImage?.let {
        AppIconArtwork.squareBitmap(context, CUSTOM_ARTWORK_PX, selection = selection)
    }
    when {
        custom != null -> setImageViewBitmap(viewId, custom)
        selection.preset.launcherIconRes != 0 -> setImageViewResource(viewId, selection.preset.launcherIconRes)
        // 1024dp 的矢量图由桌面进程解析，基础布局不给它这个负担
        PlaybackWidgetHostCompat.usesBasicViews -> setImageViewResource(viewId, R.drawable.widget_default_artwork)
        else -> setImageViewResource(viewId, R.drawable.ic_neriplayer_round)
    }
}
