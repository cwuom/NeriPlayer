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

/** 从另一侧拖过来只算换边：宽卡片在手指到达屏幕边缘之前就已经出界，不能当成要收起 */
internal fun resolveSideIslandRelease(
    onRightEdge: Boolean,
    edgeOffset: Float,
    oppositeOffset: Float,
    outwardVelocity: Float,
    collapseDistance: Float,
    flingVelocity: Float
): SideIslandRelease {
    if (edgeOffset > oppositeOffset) return SideIslandRelease(onRightEdge = !onRightEdge, collapsed = false)
    val pushedOut = edgeOffset <= -collapseDistance
    val flungOut = edgeOffset <= 0f && outwardVelocity >= flingVelocity
    return SideIslandRelease(onRightEdge = onRightEdge, collapsed = pushedOut || flungOut)
}
