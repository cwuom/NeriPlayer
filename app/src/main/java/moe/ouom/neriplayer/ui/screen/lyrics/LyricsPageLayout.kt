package moe.ouom.neriplayer.ui.screen.lyrics

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 歌词页在不同窗口下的尺寸，矮窗口收紧留白并收起底部工具栏，保证歌词仍有阅读空间 */
internal data class LyricsPageLayout(
    val tabletLandscape: Boolean,
    val tabletPortrait: Boolean,
    val short: Boolean
) {
    val horizontalPadding: Dp = if (tabletLandscape) 36.dp else 20.dp
    val verticalPadding: Dp = if (short) 4.dp else if (tabletLandscape) 14.dp else 12.dp
    val contentWidthFraction: Float = if (tabletLandscape) 0.86f else 1f
    val lyricsWidthFraction: Float = if (tabletLandscape) 0.58f else 1f
    val controlWidthFraction: Float = if (tabletLandscape) 0.72f else 1f
    val toolbarWidthFraction: Float = if (tabletLandscape) 0.58f else 1f
    val headerHeight: Dp = if (short) 48.dp else 56.dp
    val headerSpacing: Dp = if (short) 4.dp else 16.dp
    val controlPanelVerticalPadding: Dp = if (short) 0.dp else if (tabletLandscape) 6.dp else 10.dp
    val controlPanelBottomGap: Dp = if (short) 0.dp else 12.dp
}

internal fun resolveLyricsPageLayout(
    windowWidth: Dp,
    windowHeight: Dp,
    landscape: Boolean,
    smallestScreenWidthDp: Int
): LyricsPageLayout = LyricsPageLayout(
    tabletLandscape = landscape && windowWidth >= TabletLandscapeMinWidth,
    tabletPortrait = isLyricsTabletPortrait(smallestScreenWidthDp, landscape),
    short = windowHeight < ShortWindowHeight
)

private val TabletLandscapeMinWidth = 720.dp
private val ShortWindowHeight = 480.dp

internal data class LyricsTabletPortraitWidths(
    val header: Dp,
    val lyrics: Dp,
    val controls: Dp,
    val toolbar: Dp
)

internal fun isLyricsTabletPortrait(smallestScreenWidthDp: Int, isLandscape: Boolean): Boolean =
    smallestScreenWidthDp >= 600 && !isLandscape

internal fun resolveLyricsTabletPortraitWidths(availableWidth: Dp): LyricsTabletPortraitWidths {
    val readingWidth = minOf(availableWidth.coerceAtLeast(0.dp), 560.dp)
    return LyricsTabletPortraitWidths(
        header = readingWidth,
        lyrics = readingWidth,
        controls = minOf(readingWidth, 440.dp),
        toolbar = minOf(readingWidth, 400.dp)
    )
}
