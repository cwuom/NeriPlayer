package moe.ouom.neriplayer.core.player.lyrics

internal data class FloatingLyricsDragPosition(val x: Float, val y: Float)

internal fun isFloatingLyricsLandscape(screenWidthPx: Int, screenHeightPx: Int): Boolean {
    return screenWidthPx > screenHeightPx
}

internal fun resolveFloatingLyricsDragPosition(
    xPx: Int,
    yPx: Int,
    horizontalRangePx: Int,
    verticalRange: IntRange
): FloatingLyricsDragPosition {
    val safeHorizontalRange = horizontalRangePx.coerceAtLeast(0)
    val x = if (safeHorizontalRange == 0) {
        0f
    } else {
        xPx.coerceIn(0, safeHorizontalRange) / safeHorizontalRange.toFloat()
    }
    val yRangeSize = (verticalRange.last - verticalRange.first).coerceAtLeast(1)
    val y = (yPx.coerceIn(verticalRange.first, verticalRange.last) - verticalRange.first) /
        yRangeSize.toFloat()
    return FloatingLyricsDragPosition(x = x, y = y)
}
