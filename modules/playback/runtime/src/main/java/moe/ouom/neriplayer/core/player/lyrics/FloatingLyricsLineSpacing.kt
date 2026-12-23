package moe.ouom.neriplayer.core.player.lyrics

import android.graphics.Paint
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE

/**
 * 悬浮窗两行文字之间增减的像素，设置里的预览也用它。
 * 只缩放字体行高超出字号的部分，单行高度不变，文字不会互相压住。
 */
fun resolveFloatingLyricsLineSpacingPx(metrics: Paint.FontMetrics, textSizePx: Float, lineSpacingScale: Float): Float =
    (metrics.descent - metrics.ascent - textSizePx).coerceAtLeast(0f) *
        (lineSpacingScale - DEFAULT_LYRIC_LINE_SPACING_SCALE)
