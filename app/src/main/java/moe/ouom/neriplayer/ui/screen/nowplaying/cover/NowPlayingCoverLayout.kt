package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingLyricsBoundsTransform
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingLyricsSharedTransitionElement
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.util.hasKnownEmptyLocalCover

internal fun shouldOpenNowPlayingCoverPreviewOnTap(song: SongItem?): Boolean =
    song != null && !song.isLocalSong()

internal fun shouldOpenNowPlayingCoverPreviewOnLongPress(song: SongItem?): Boolean =
    song != null

internal fun buildNowPlayingCoverSource(
    coverUrl: String?,
    songKey: String?,
    songKeyAliases: List<String>,
    assetRootGeneration: Long,
    assetSongRevision: Long,
    song: SongItem?
): NowPlayingCoverSource {
    val clearCover = song.hasKnownEmptyLocalCover()
    return NowPlayingCoverSource(
        coverUrl = coverUrl.takeUnless { clearCover },
        songKey = songKey,
        songKeyAliases = songKeyAliases,
        cacheKey = buildNowPlayingCoverCacheKey(
            coverUrl, assetRootGeneration, assetSongRevision
        ),
        contentDescription = song?.displayName().orEmpty(),
        clearCover = clearCover,
        original = EmbeddedCoverOriginal.of(song, coverUrl)
    )
}

internal data class NowPlayingCoverViewport(
    val windowWidth: Dp,
    val landscape: Boolean,
    val wideLandscape: Boolean
)

@Composable
internal fun currentNowPlayingCoverViewport(): NowPlayingCoverViewport {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    return resolveNowPlayingCoverViewport(width, LocalConfiguration.current.orientation)
}

internal fun resolveNowPlayingCoverSize(
    wideLandscape: Boolean,
    landscape: Boolean,
    windowWidth: Dp,
    maxWidth: Dp,
    maxHeight: Dp
): Dp = when {
    wideLandscape -> minOf(windowWidth * 0.40f, maxWidth * 0.82f, maxHeight * 0.42f)
    landscape -> minOf(windowWidth * 0.45f, maxHeight * 0.5f, maxWidth)
    // 竖屏封面是视觉主角, 让它接近七成宽而不是只占一半多
    else -> minOf(maxWidth * 0.72f, maxHeight * 0.65f)
}

/** 父布局已经按约束算好封面边长, 面板只铺满给定的高度 */
internal val NowPlayingParentSizedCover = Dp.Infinity

internal fun resolveNowPlayingAdaptiveCoverSize(
    maxWidth: Dp,
    maxHeight: Dp,
    preferredSize: Dp
): Dp = minOf(maxWidth, maxHeight, preferredSize).coerceAtLeast(0.dp)

internal fun resolveNowPlayingCoverViewport(windowWidth: Dp, orientation: Int): NowPlayingCoverViewport {
    val landscape = orientation == Configuration.ORIENTATION_LANDSCAPE
    return NowPlayingCoverViewport(windowWidth, landscape, landscape && windowWidth >= 480.dp)
}

internal fun nowPlayingCoverArtworkAlpha(flight: SharedCoverFlightState?): Float =
    if (flight?.hidesCovers == true) 0f else 1f

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
internal fun Modifier.nowPlayingCoverSharedModifier(
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope
): Modifier = with(sharedTransitionScope) {
    this@nowPlayingCoverSharedModifier.sharedElement(
        rememberSharedContentState(NowPlayingLyricsSharedTransitionElement.COVER.key),
        boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
        animatedVisibilityScope = animatedVisibilityScope
    )
}

private const val NowPlayingCoverPausedScale = 0.86f

/**
 * Clean 暂停时封面收进一圈, 播放时弹回满尺寸; 沉浸模式同样生效, 宽横屏和歌词并排时保持不动
 * Material 的形变播放键已经表达了播放状态, 封面始终满尺寸
 */
internal fun nowPlayingCoverRestScale(playing: Boolean, wideLandscape: Boolean, clean: Boolean): Float =
    if (clean && !playing && !wideLandscape) NowPlayingCoverPausedScale else 1f

internal fun coverSurfaceColor(coverUrl: String?, placeholder: Color): Color =
    if (coverUrl == null) placeholder else Color.Transparent

@Composable
internal fun NowPlayingCoverBitmap(bitmap: ImageBitmap, contentDescription: String?) {
    Image(
        bitmap = bitmap,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
internal fun NowPlayingCoverPlaceholder(flight: NowPlayingLyricsCoverFlight? = null) {
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.MusicNote,
            contentDescription = null,
            modifier = if (flight == null) Modifier else Modifier.graphicsLayer {
                // 只有底色随封面伸缩，缺图时音符保持端点的固有尺寸
                val current = flight.measuredBounds() ?: return@graphicsLayer
                val cover = flight.targetBounds(lyrics = false)
                scaleX = cover.width.roundToInt() / maxOf(current.width.roundToInt().toFloat(), size.width)
                scaleY = cover.height.roundToInt() / maxOf(current.height.roundToInt().toFloat(), size.height)
            },
            tint = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}
