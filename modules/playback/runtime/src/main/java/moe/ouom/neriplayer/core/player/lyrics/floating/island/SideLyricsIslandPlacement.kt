package moe.ouom.neriplayer.core.player.lyrics.floating.island

import kotlin.math.roundToInt

internal data class SideIslandArea(
    val screenWidth: Int,
    val top: Int,
    val bottom: Int,
    val leftInset: Int = 0,
    val rightInset: Int = 0
) {
    fun edgeInset(onRightEdge: Boolean): Int = if (onRightEdge) rightInset else leftInset
}

internal data class SideIslandRelease(val onRightEdge: Boolean, val collapsed: Boolean)

/** 展开后的歌词从这里往下长，收起的边线也停在这里，换句时开头不会跳动 */
internal fun sideIslandTop(positionY: Float, area: SideIslandArea, handleHeight: Int, contentHeight: Int): Int {
    val range = (area.bottom - area.top - handleHeight).coerceAtLeast(0)
    val anchor = area.top + (range * positionY).roundToInt()
    return clampSideIslandTop(anchor, area, contentHeight)
}

internal fun clampSideIslandTop(top: Int, area: SideIslandArea, contentHeight: Int): Int =
    top.coerceAtMost(area.bottom - contentHeight).coerceAtLeast(area.top)

internal fun sideIslandPositionY(top: Int, area: SideIslandArea, handleHeight: Int): Float {
    val range = area.bottom - area.top - handleHeight
    if (range <= 0) return 0f
    return ((top - area.top) / range.toFloat()).coerceIn(0f, 1f)
}

internal fun mirroredSideIslandOffset(edgeOffset: Float, screenWidth: Int, islandWidth: Float, margin: Float): Float =
    screenWidth - 2f * margin - islandWidth - edgeOffset

/** 从屏幕中间甩过来只算换边，已经贴边还往外推或往外甩才收成边线 */
internal fun resolveSideIslandRelease(
    onRightEdge: Boolean,
    edgeOffset: Float,
    oppositeOffset: Float,
    outwardVelocity: Float,
    collapseDistance: Float,
    flingVelocity: Float
): SideIslandRelease {
    val staysOnEdge = edgeOffset <= oppositeOffset
    val offset = if (staysOnEdge) edgeOffset else oppositeOffset
    val velocity = if (staysOnEdge) outwardVelocity else -outwardVelocity
    val pushedOut = offset <= -collapseDistance
    val flungOut = offset <= 0f && velocity >= flingVelocity
    return SideIslandRelease(
        onRightEdge = if (staysOnEdge) onRightEdge else !onRightEdge,
        collapsed = pushedOut || flungOut
    )
}
