package moe.ouom.neriplayer.ui.component.lyrics

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LYRIC_LINE_SPACING_SCALE

internal val LocalLyricLineSpacingScale = compositionLocalOf { DEFAULT_LYRIC_LINE_SPACING_SCALE }

// 空间不足时先让出上一行的区域，再收窄当前行两侧的垂直留白
internal fun fitFocusedLyricOffset(
    preferred: Dp,
    viewportHeight: Dp,
    lineHeight: Dp,
    verticalPadding: Dp
): Dp {
    val space = (viewportHeight - lineHeight).coerceAtLeast(0.dp)
    val bottomPadding = minOf(verticalPadding, space / 2)
    return minOf(preferred, space - bottomPadding - verticalPadding)
}

internal fun Density.syncedLyricCenterPadding(
    viewportHeight: Dp,
    centerPadding: Dp,
    fontSize: TextUnit
): Dp {
    val preferred = viewportHeight / 2.5f
    if (!fontSize.isSp) return preferred
    val lineHeight = resolveLyricLineHeight(fontSize, LYRIC_LINE_HEIGHT_MULTIPLIER).toDp()
    return fitFocusedLyricOffset(preferred, viewportHeight, lineHeight, centerPadding / 2).coerceAtLeast(0.dp)
}
