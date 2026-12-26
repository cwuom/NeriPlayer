package moe.ouom.neriplayer.ui.tv.player

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max as maxDp
import androidx.compose.ui.unit.min

private const val WideRatio = 1.15f
private const val CoverWidthShare = 0.34f
private const val CenterShare = 0.225f
private const val GapShare = 0.055f
private const val LettersPerLine = 15.5f
private const val PortraitCoverShare = 0.52f
private const val PortraitCoverHeightShare = 0.28f

private val MaxCover = 296.dp
private val MinCover = 132.dp
private val MinBlock = 240.dp

/** 这一排按钮要这么宽才不挤，再窄就一起缩小 */
private val FullButtons = 280.dp

/** 封面以外要占的高度：歌名、歌手、进度、按钮，再加上下两边的空 */
private val BlockRest = 254.dp
private val MinGap = 40.dp
private val PortraitBlock = 560.dp

/** 播放页在这块屏幕上的摆法，横着的屏幕左边一块、右边歌词，竖着的从上往下排 */
@Immutable
internal class TvPlayerFrame(
    val wide: Boolean,
    val cover: Dp,
    /** 封面、歌名、进度和按钮同宽，左右对齐成一块 */
    val block: Dp,
    /** 这一块的中线离屏幕左边多远 */
    val center: Dp,
    val lyricsStart: Dp,
    val lyricSize: Float
) {
    val buttonScale: Float get() = if (wide) (block / FullButtons).coerceAtMost(1f) else 1f
}

internal fun tvPlayerFrame(width: Dp, height: Dp, edge: Dp): TvPlayerFrame {
    if (width < height * WideRatio) {
        val cover = min(width * PortraitCoverShare, height * PortraitCoverHeightShare)
        val room = width - edge * 2
        return TvPlayerFrame(wide = false, cover, block = min(room, PortraitBlock), center = width / 2, lyricsStart = edge, lyricSize = lyricSize(room))
    }
    val cover = min(min(MaxCover, width * CoverWidthShare), height - BlockRest).coerceAtLeast(MinCover)
    val block = maxDp(cover, MinBlock)
    val center = maxDp(width * CenterShare, edge + block / 2)
    val start = center + block / 2 + maxDp(width * GapShare, MinGap)
    return TvPlayerFrame(wide = true, cover, block, center, start, lyricSize(width - edge - start))
}

/** 一行大约放得下十五个汉字，太窄时宁可换行也不缩得看不清 */
private fun lyricSize(room: Dp): Float = (room / LettersPerLine).coerceIn(26.dp, 36.dp).value
