package moe.ouom.neriplayer.ui.component.appicon

import android.graphics.drawable.AdaptiveIconDrawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.appicon.AppIconArtwork
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.appicon.AppIconStore
import moe.ouom.neriplayer.ui.theme.ContinuousRoundedCornerShape
import moe.ouom.neriplayer.ui.theme.NeriDesign

@Composable
internal fun rememberAppIconSelection(): AppIconSelection {
    val context = LocalContext.current
    val selection by remember(context) { AppIconStore.selection(context) }.collectAsState()
    return selection
}

/** 当前应用图标，换图标后自动更新；传入 [selection] 可以画还没有生效的选择 */
@Composable
internal fun rememberAppIcon(selection: AppIconSelection = rememberAppIconSelection()): AdaptiveIconDrawable? {
    val context = LocalContext.current
    return remember(context, selection) { AppIconArtwork.drawable(context, selection) }
}

/** 用作封面加载失败时的占位图 */
@Composable
internal fun rememberAppIconPainter(sizePx: Int): Painter? {
    val context = LocalContext.current
    val selection = rememberAppIconSelection()
    return remember(context, selection, sizePx) {
        AppIconArtwork.squareBitmap(context, sizePx, selection = selection)?.let { BitmapPainter(it.asImageBitmap()) }
    }
}

/** 应用内统一的图标外形，跟随当前界面风格 */
@Composable
internal fun appIconShape(size: Dp): Shape =
    if (NeriDesign.isClean) ContinuousRoundedCornerShape(size * 0.28f) else RoundedCornerShape(size * 0.3f)

@Composable
internal fun AppIconImage(icon: AdaptiveIconDrawable?, size: Dp, modifier: Modifier = Modifier) {
    val shape = appIconShape(size)
    // 深色图标落在深色面板上时靠这圈细线分出边界
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    Canvas(modifier.clip(shape).border(0.5.dp, outline, shape)) { drawAppIcon(icon) }
}

/** 铺满当前画布，裁成什么形状由调用方决定 */
internal fun DrawScope.drawAppIcon(icon: AdaptiveIconDrawable?, alpha: Float = 1f) {
    if (icon == null || alpha <= 0f) return
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        val saved = if (alpha < 1f) {
            native.saveLayerAlpha(0f, 0f, size.width, size.height, (alpha * 255).roundToInt())
        } else {
            native.save()
        }
        AppIconArtwork.drawLayers(icon, native, size.width.roundToInt(), size.height.roundToInt())
        native.restoreToCount(saved)
    }
}
