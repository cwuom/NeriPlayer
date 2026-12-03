package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.core.spring
import android.content.Context
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import coil.compose.AsyncImage
import coil.request.ImageRequest
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.component.playback.NowPlayingCoverPreviewDialog
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceBadge
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceType
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingLyricsBoundsTransform
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingLyricsSharedTransitionElement
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState
import moe.ouom.neriplayer.ui.animation.sharedCoverTarget
import moe.ouom.neriplayer.ui.util.hasKnownEmptyLocalCover
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

private const val NowPlayingCoverImageCrossfadeMs = 220

internal fun shouldOpenNowPlayingCoverPreviewOnTap(song: SongItem?): Boolean =
    song != null && !song.isLocalSong()

internal fun shouldOpenNowPlayingCoverPreviewOnLongPress(song: SongItem?): Boolean =
    song != null

@Composable
internal fun rememberNowPlayingCoverOwner(): NowPlayingCoverOwner {
    val scope = rememberCoroutineScope()
    val owner = remember(scope) { NowPlayingCoverOwner(scope) }
    DisposableEffect(owner) { onDispose(owner::close) }
    return owner
}

internal data class NowPlayingCoverSource(
    val coverUrl: String?,
    val songKey: String?,
    val songKeyAliases: List<String>,
    val cacheKey: String,
    val contentDescription: String,
    val clearCover: Boolean = false
)

internal fun buildNowPlayingCoverSource(
    coverUrl: String?,
    songKey: String?,
    songKeyAliases: List<String>,
    downloadPresenceVersion: Int,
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
            coverUrl, downloadPresenceVersion, assetRootGeneration, assetSongRevision
        ),
        contentDescription = song?.displayName().orEmpty(),
        clearCover = clearCover
    )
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

internal data class NowPlayingCoverViewport(
    val windowWidth: Dp,
    val landscape: Boolean,
    val wideLandscape: Boolean
)

internal fun resolveNowPlayingCoverViewport(windowWidth: Dp, orientation: Int): NowPlayingCoverViewport {
    val landscape = orientation == Configuration.ORIENTATION_LANDSCAPE
    return NowPlayingCoverViewport(windowWidth, landscape, landscape && windowWidth >= 480.dp)
}

@Composable
internal fun currentNowPlayingCoverViewport(): NowPlayingCoverViewport {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    return resolveNowPlayingCoverViewport(width, LocalConfiguration.current.orientation)
}

internal fun nowPlayingCoverArtworkAlpha(flight: SharedCoverFlightState?): Float =
    if (flight?.hidesCovers == true) 0f else 1f

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
internal fun NowPlayingCoverPanel(
    owner: NowPlayingCoverOwner,
    source: NowPlayingCoverSource,
    song: SongItem?,
    previewSessionKey: String?,
    offlineMode: Boolean,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    showSourceBadge: Boolean,
    animateSourceBadge: Boolean,
    playbackSourceType: PlaybackSourceType?,
    onPreviewUnavailable: () -> Unit,
    modifier: Modifier,
    preferredSize: Dp? = null,
    coverFlight: NowPlayingLyricsCoverFlight? = null
) {
    val viewport = currentNowPlayingCoverViewport()
    NowPlayingCoverSizedPanel(
        owner, source, song, previewSessionKey, offlineMode,
        sharedTransitionScope, animatedVisibilityScope, showSourceBadge,
        animateSourceBadge, playbackSourceType, onPreviewUnavailable,
        viewport, modifier, preferredSize, coverFlight
    )
}

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
private fun NowPlayingCoverSizedPanel(
    owner: NowPlayingCoverOwner,
    source: NowPlayingCoverSource,
    song: SongItem?,
    previewSessionKey: String?,
    offlineMode: Boolean,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    showSourceBadge: Boolean,
    animateSourceBadge: Boolean,
    playbackSourceType: PlaybackSourceType?,
    onPreviewUnavailable: () -> Unit,
    viewport: NowPlayingCoverViewport,
    modifier: Modifier,
    preferredSize: Dp?,
    coverFlight: NowPlayingLyricsCoverFlight?
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier = modifier) {
        val coverSize = if (preferredSize != null) {
            resolveNowPlayingAdaptiveCoverSize(maxWidth, maxHeight, preferredSize)
        } else {
            resolveNowPlayingCoverSize(
                viewport.wideLandscape, viewport.landscape, viewport.windowWidth, maxWidth, maxHeight
            )
        }
        val requestSizePx = with(density) { coverSize.roundToPx().coerceAtLeast(256) }
        val sharedCoverFlight = LocalSharedCoverFlight.current
        val playbackRequested by LocalNowPlayingPlaybackSource.current
            .playbackControlPlayingFlow.collectAsStateWithLifecycle()
        val restScale by animateFloatAsState(
            targetValue = nowPlayingCoverRestScale(
                playing = playbackRequested,
                wideLandscape = viewport.wideLandscape,
                clean = NeriDesign.isClean
            ),
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 260f),
            label = "now_playing_cover_rest_scale"
        )
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(coverSize)
                // the source badge rides with the artwork, so it hides while the artwork flies
                .graphicsLayer {
                    alpha = nowPlayingCoverArtworkAlpha(sharedCoverFlight)
                    scaleX = restScale
                    scaleY = restScale
                }
        ) {
            NowPlayingCoverPanelImage(
                owner = owner,
                content = NowPlayingCoverPanelImageContent(source, offlineMode, requestSizePx),
                preview = NowPlayingCoverPanelPreview(song, previewSessionKey, onPreviewUnavailable),
                sharedTransitionScope = sharedTransitionScope,
                animatedVisibilityScope = animatedVisibilityScope,
                coverFlight = coverFlight
            )
            NowPlayingCoverSourceBadge(
                showSourceBadge, animateSourceBadge, playbackSourceType,
                Modifier.align(Alignment.BottomEnd).padding(10.dp), coverFlight
            )
        }
    }
}

private data class NowPlayingCoverPanelImageContent(
    val source: NowPlayingCoverSource,
    val offlineMode: Boolean,
    val requestSizePx: Int
)

private data class NowPlayingCoverPanelPreview(
    val song: SongItem?,
    val sessionKey: String?,
    val onUnavailable: () -> Unit
) {
    fun action(owner: NowPlayingCoverOwner, coverUrl: String?, longPress: Boolean): () -> Unit = {
        owner.openPreviewOrNotify(song, longPress, sessionKey, coverUrl, onUnavailable)
    }
}

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
private fun NowPlayingCoverPanelImage(
    owner: NowPlayingCoverOwner,
    content: NowPlayingCoverPanelImageContent,
    preview: NowPlayingCoverPanelPreview,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    coverFlight: NowPlayingLyricsCoverFlight?
) {
    val sharedModifier = if (coverFlight != null) {
        Modifier.nowPlayingCoverFlightEndpoint(coverFlight)
    } else {
        Modifier.nowPlayingCoverSharedModifier(sharedTransitionScope, animatedVisibilityScope)
    }
    NowPlayingCoverInteractiveImage(owner, content, preview, sharedModifier)
}

@Composable
@OptIn(ExperimentalSharedTransitionApi::class)
private fun Modifier.nowPlayingCoverSharedModifier(
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope
): Modifier = with(sharedTransitionScope) {
    this@nowPlayingCoverSharedModifier.sharedElement(
        rememberSharedContentState(NowPlayingLyricsSharedTransitionElement.COVER.key),
        boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
        animatedVisibilityScope = animatedVisibilityScope
    )
}

@Composable
private fun NowPlayingCoverInteractiveImage(
    owner: NowPlayingCoverOwner,
    content: NowPlayingCoverPanelImageContent,
    preview: NowPlayingCoverPanelPreview,
    modifier: Modifier
) {
    val source = content.source
    NowPlayingCoverFrame(
        surfaceColor = coverSurfaceColor(source.coverUrl, MaterialTheme.colorScheme.primaryContainer),
        onTap = preview.song?.let { preview.action(owner, source.coverUrl, longPress = false) },
        onLongPress = preview.action(owner, source.coverUrl, longPress = true),
        modifier = Modifier.fillMaxSize()
            .then(modifier)
            .sharedCoverTarget(NowPlayingCoverCornerRadius)
    ) {
        StableNowPlayingCoverImage(
            owner = owner,
            coverUrl = source.coverUrl,
            songKey = source.songKey,
            songKeyAliases = source.songKeyAliases,
            context = LocalContext.current,
            coverRequestSizePx = content.requestSizePx,
            offlineMode = content.offlineMode,
            coverCacheKey = source.cacheKey,
            contentDescription = source.contentDescription,
            modifier = Modifier.fillMaxSize(),
            clearCover = source.clearCover
        )
    }
}

private const val NowPlayingCoverPausedScale = 0.86f

/**
 * Clean 暂停时封面收进一圈, 播放时弹回满尺寸; 沉浸模式同样生效, 宽横屏和歌词并排时保持不动
 * Material 的形变播放键已经表达了播放状态, 封面始终满尺寸
 */
internal fun nowPlayingCoverRestScale(playing: Boolean, wideLandscape: Boolean, clean: Boolean): Float =
    if (clean && !playing && !wideLandscape) NowPlayingCoverPausedScale else 1f

private fun coverSurfaceColor(coverUrl: String?, placeholder: Color): Color =
    if (coverUrl == null) placeholder else Color.Transparent

@Composable
internal fun NowPlayingCoverSourceBadge(
    show: Boolean,
    animate: Boolean,
    sourceType: PlaybackSourceType?,
    modifier: Modifier,
    coverFlight: NowPlayingLyricsCoverFlight? = null
) {
    val binding = NowPlayingCoverBadgeDrawingBinding(LocalSharedCoverFlight.current, coverFlight)
    val unobscured by rememberNowPlayingCoverBadgeUnobscured(binding)
    val visibleSource = sourceType.takeIf { show && unobscured }
    val scale = rememberNowPlayingCoverBadgeScale(animate, visibleSource)
    NowPlayingCoverVisibleBadge(visibleSource, scale, modifier)
}

private data class NowPlayingCoverBadgeDrawingBinding(
    val parentFlight: SharedCoverFlightState?,
    val coverFlight: NowPlayingLyricsCoverFlight?
) {
    val unobscured: Boolean
        get() {
            val parent = parentFlight
            val child = coverFlight
            if (parent != null && (parent.linked || parent.hidesCovers)) return false
            return child == null || !child.hidesEndpoints
        }
}

@Composable
private fun rememberNowPlayingCoverBadgeUnobscured(
    binding: NowPlayingCoverBadgeDrawingBinding
): State<Boolean> = remember(binding) {
    derivedStateOf(structuralEqualityPolicy()) { binding.unobscured }
}

@Composable
private fun rememberNowPlayingCoverBadgeScale(
    animate: Boolean,
    sourceType: PlaybackSourceType?
): State<Float> {
    val input = NowPlayingCoverBadgeEntryInput(animate, sourceType)
    val enterReady = rememberNowPlayingCoverBadgeEnterReady(input)
    return animateFloatAsState(
        targetValue = nowPlayingCoverBadgeScaleTarget(enterReady, sourceType),
        animationSpec = nowPlayingCoverBadgeAnimationSpec(animate && enterReady),
        label = "cover_source_badge_scale"
    )
}

private data class NowPlayingCoverBadgeEntryInput(
    val animate: Boolean,
    val sourceType: PlaybackSourceType?
)

@Stable
private class NowPlayingCoverBadgeEntryOwner {
    private var input: NowPlayingCoverBadgeEntryInput? = null
    var enterReady by mutableStateOf(false)
        private set

    fun updateInput(next: NowPlayingCoverBadgeEntryInput) {
        if (input == next) return
        input = next
        enterReady = !next.animate
    }

    suspend fun awaitEntry(expected: NowPlayingCoverBadgeEntryInput) {
        if (!expected.animate || expected.sourceType == null) return
        // 等真实封面接回绘制后再开始，避免入场动画在父转场里提前播完
        withFrameNanos { }
        if (input == expected) enterReady = true
    }
}

@Composable
private fun rememberNowPlayingCoverBadgeEnterReady(
    input: NowPlayingCoverBadgeEntryInput
): Boolean {
    val owner = remember { NowPlayingCoverBadgeEntryOwner() }
    owner.updateInput(input)
    LaunchedEffect(input) { owner.awaitEntry(input) }
    return owner.enterReady
}

internal fun nowPlayingCoverBadgeScaleTarget(show: Boolean, sourceType: PlaybackSourceType?): Float =
    if (show && sourceType != null) 1f else 0f

private fun nowPlayingCoverBadgeAnimationSpec(animate: Boolean): AnimationSpec<Float> =
    if (animate) tween(durationMillis = 520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))
    else snap()

@Composable
private fun NowPlayingCoverVisibleBadge(
    sourceType: PlaybackSourceType?,
    scale: State<Float>,
    modifier: Modifier
) {
    sourceType?.let { source -> NowPlayingCoverBadgeImage(source, scale, modifier) }
}

@Composable
private fun NowPlayingCoverBadgeImage(
    source: PlaybackSourceType,
    scale: State<Float>,
    modifier: Modifier
) {
    PlaybackSourceBadge(
        source = source,
        modifier = modifier.graphicsLayer {
            val value = scale.value
            transformOrigin = TransformOrigin.Center
            scaleX = value
            scaleY = value
            alpha = value
        }
    )
}

@Composable
internal fun NowPlayingCoverPreviewHost(
    owner: NowPlayingCoverOwner,
    previewSessionKey: String?,
    coverUrl: String?,
    songName: String,
    offlineMode: Boolean,
    onDownload: () -> Unit
) {
    NowPlayingCoverPreviewSessionEffect(owner, previewSessionKey)
    NowPlayingCoverActivePreviewHost(
        owner, owner.visiblePreviewUrl(previewSessionKey, coverUrl), songName, offlineMode, onDownload
    )
}

@Composable
private fun NowPlayingCoverPreviewSessionEffect(
    owner: NowPlayingCoverOwner,
    previewSessionKey: String?
) {
    SideEffect { owner.onPreviewSessionChanged(previewSessionKey) }
}

@Composable
private fun NowPlayingCoverActivePreviewHost(
    owner: NowPlayingCoverOwner,
    visibleUrl: String?,
    songName: String,
    offlineMode: Boolean,
    onDownload: () -> Unit
) {
    if (visibleUrl == null) return
    NowPlayingCoverPreviewDialog(
        coverUrl = visibleUrl,
        songName = songName,
        offlineMode = offlineMode,
        onDownload = owner.downloadPreviewAction(onDownload),
        onDismiss = owner::closePreview
    )
}

@Composable
internal fun StableNowPlayingCoverImage(
    owner: NowPlayingCoverOwner,
    coverUrl: String?,
    songKey: String?,
    context: Context,
    coverRequestSizePx: Int,
    offlineMode: Boolean,
    coverCacheKey: String?,
    contentDescription: String?,
    modifier: Modifier,
    songKeyAliases: List<String>,
    clearCover: Boolean = false
) {
    val presentation = rememberNowPlayingCoverPresentation(
        owner, coverUrl, songKey, coverCacheKey, songKeyAliases, clearCover
    )
    NowPlayingCoverSurface(
        owner, presentation, context, coverRequestSizePx, offlineMode,
        contentDescription, modifier
    )
}

@Composable
private fun rememberNowPlayingCoverPresentation(
    owner: NowPlayingCoverOwner,
    coverUrl: String?,
    songKey: String?,
    coverCacheKey: String?,
    songKeyAliases: List<String>,
    clearCover: Boolean
): NowPlayingCoverPresentation {
    val request = owner.requestFor(NowPlayingCoverRequestInput(coverUrl, songKey, coverCacheKey, clearCover))
    // 封面页重建时只从当前歌曲恢复，留在页面内切歌时才保留交接帧
    var surfaceFrame by remember(owner) { mutableStateOf<NowPlayingCoverFrame?>(null) }
    val presentation = owner.presentation(request, songKey, songKeyAliases, fallbackFrame = surfaceFrame)
    SideEffect {
        surfaceFrame = presentation.visibleFrame
        owner.onPresented(songKey, presentation)
    }
    return presentation
}

@Composable
internal fun PassiveNowPlayingCoverImage(
    owner: NowPlayingCoverOwner,
    source: NowPlayingCoverSource,
    modifier: Modifier
) {
    val request = owner.requestFor(
        NowPlayingCoverRequestInput(source.coverUrl, source.songKey, source.cacheKey, source.clearCover)
    )
    var surfaceFrame by remember(owner) { mutableStateOf<NowPlayingCoverFrame?>(null) }
    val presentation = owner.presentation(
        request, source.songKey, source.songKeyAliases, fallbackFrame = surfaceFrame
    )
    val animateVisibleFrame = shouldAnimateNowPlayingCoverFrame(surfaceFrame, presentation.visibleFrame)
    // 被动层只维护自己的渐变，不与新挂载的端点争写 owner 的上一帧
    SideEffect { surfaceFrame = presentation.visibleFrame }
    Box(modifier = modifier) {
        Crossfade(
            targetState = presentation.visibleFrame,
            animationSpec = if (animateVisibleFrame) {
                tween(durationMillis = NowPlayingCoverImageCrossfadeMs)
            } else snap(),
            label = "NowPlayingPassiveCoverImage"
        ) { frame ->
            val bitmap = frame?.decodedBitmap
            if (bitmap != null) {
                NowPlayingCoverBitmap(bitmap, source.contentDescription)
            } else {
                NowPlayingCoverPlaceholder()
            }
        }
    }
}

@Composable
private fun NowPlayingCoverSurface(
    owner: NowPlayingCoverOwner,
    presentation: NowPlayingCoverPresentation,
    context: Context,
    sizePx: Int,
    offlineMode: Boolean,
    contentDescription: String?,
    modifier: Modifier
) {
    Box(modifier = modifier) {
        Crossfade(
            targetState = presentation.visibleFrame,
            animationSpec = if (presentation.animateVisibleFrame) {
                tween(durationMillis = NowPlayingCoverImageCrossfadeMs)
            } else snap(),
            label = "NowPlayingCoverImage"
        ) { frame ->
            NowPlayingCoverFrameContent(
                owner, presentation.requestedCover, frame, context, sizePx,
                offlineMode, contentDescription
            )
        }
        NowPlayingCoverPreload(owner, presentation, context, sizePx, offlineMode)
    }
}

@Composable
private fun NowPlayingCoverFrameContent(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest?,
    frame: NowPlayingCoverFrame?,
    context: Context,
    sizePx: Int,
    offlineMode: Boolean,
    contentDescription: String?
) {
    if (frame == null) {
        NowPlayingCoverPlaceholder()
        return
    }
    NowPlayingCoverLoadedFrame(
        owner, request, frame, context, sizePx, offlineMode, contentDescription
    )
}

@Composable
private fun NowPlayingCoverLoadedFrame(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest?,
    frame: NowPlayingCoverFrame,
    context: Context,
    sizePx: Int,
    offlineMode: Boolean,
    contentDescription: String?
) {
    val bitmap = frame.decodedBitmap
    if (bitmap != null) {
        NowPlayingCoverBitmap(bitmap, contentDescription)
    } else {
        NowPlayingCoverAsyncFrame(
            owner, request, frame, context, sizePx, offlineMode, contentDescription
        )
    }
}

@Composable
private fun NowPlayingCoverBitmap(bitmap: ImageBitmap, contentDescription: String?) {
    Image(
        bitmap = bitmap,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun NowPlayingCoverPlaceholder() {
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}

@Composable
private fun NowPlayingCoverAsyncFrame(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest?,
    frame: NowPlayingCoverFrame,
    context: Context,
    sizePx: Int,
    offlineMode: Boolean,
    contentDescription: String?
) {
    val model = rememberNowPlayingCoverImageRequest(
        NowPlayingCoverImageInput(context, frame, sizePx, offlineMode)
    )
    NowPlayingCoverKeyedAsyncFrame(owner, request, frame, model, sizePx, contentDescription)
}

@Composable
private fun NowPlayingCoverKeyedAsyncFrame(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest?,
    frame: NowPlayingCoverFrame,
    model: ImageRequest,
    sizePx: Int,
    contentDescription: String?
) {
    key(frame.requestToken) {
        NowPlayingCoverAsyncImage(owner, request, frame, model, sizePx, contentDescription)
    }
}

@Composable
private fun NowPlayingCoverAsyncImage(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest?,
    frame: NowPlayingCoverFrame,
    model: ImageRequest,
    sizePx: Int,
    contentDescription: String?
) {
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
        onSuccess = { state -> owner.completeVisibleFrame(request, frame, state, sizePx) },
        onError = { owner.rejectVisibleFrame(request, frame) }
    )
}

@Composable
private fun NowPlayingCoverPreload(
    owner: NowPlayingCoverOwner,
    presentation: NowPlayingCoverPresentation,
    context: Context,
    sizePx: Int,
    offlineMode: Boolean
) {
    val request = presentation.requestedCover ?: return
    NowPlayingCoverPreloadRequest(owner, request, presentation, context, sizePx, offlineMode)
}

@Composable
private fun NowPlayingCoverPreloadRequest(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest,
    presentation: NowPlayingCoverPresentation,
    context: Context,
    sizePx: Int,
    offlineMode: Boolean
) {
    if (!shouldPreloadNowPlayingCover(request, presentation.failedRequest, presentation.visibleFrame)) return
    NowPlayingCoverPreloadKeyed(owner, request, context, sizePx, offlineMode)
}

@Composable
private fun NowPlayingCoverPreloadKeyed(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest,
    context: Context,
    sizePx: Int,
    offlineMode: Boolean
) {
    val model = rememberNowPlayingCoverImageRequest(
        NowPlayingCoverImageInput(context, request.frame, sizePx, offlineMode)
    )
    NowPlayingCoverKeyedPreloadImage(owner, request, model, sizePx)
}

@Composable
private fun NowPlayingCoverKeyedPreloadImage(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest,
    model: ImageRequest,
    sizePx: Int
) {
    key(request.requestToken) {
        NowPlayingCoverPreloadImage(owner, request, model, sizePx)
    }
}

@Composable
private fun NowPlayingCoverPreloadImage(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest,
    model: ImageRequest,
    sizePx: Int
) {
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0f },
        onSuccess = { state -> owner.completeDecodedFrame(request, request.frame, state, sizePx) },
        onError = { owner.rejectDecodedFrame(request.frame, request) }
    )
}

internal fun shouldPreloadNowPlayingCover(
    request: NowPlayingCoverRequest?,
    failedRequest: NowPlayingCoverRequest?,
    visibleFrame: NowPlayingCoverFrame?
): Boolean = request != null && failedRequest == null &&
    !sameNowPlayingCoverSource(request.frame, visibleFrame)

private data class NowPlayingCoverImageInput(
    val context: Context,
    val frame: NowPlayingCoverFrame,
    val sizePx: Int,
    val offlineMode: Boolean
)

@Composable
private fun rememberNowPlayingCoverImageRequest(input: NowPlayingCoverImageInput): ImageRequest =
    remember(input) {
        nowPlayingCoverImageRequest(input.context, input.frame, input.sizePx, input.offlineMode)
    }

private fun nowPlayingCoverImageRequest(
    context: Context,
    frame: NowPlayingCoverFrame,
    sizePx: Int,
    offlineMode: Boolean
) = offlineCachedImageRequest(
    context = context,
    data = frame.coverUrl,
    sizePx = sizePx,
    allowHardware = false,
    crossfade = false,
    offlineMode = offlineMode,
    cacheKey = frame.cacheKey
)
