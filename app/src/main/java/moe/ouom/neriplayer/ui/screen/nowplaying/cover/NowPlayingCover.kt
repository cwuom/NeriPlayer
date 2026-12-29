package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.LocalVinylPlayer
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.coverFraction
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.NowPlayingCoverMount
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.collectPlaybackRequested
import android.content.Context
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import moe.ouom.neriplayer.ui.playback.gesture.OpenWantedCover
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.playback.NowPlayingCoverPreviewDialog
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceType
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.util.media.RetainedPlaybackCoverBitmap
import moe.ouom.neriplayer.util.media.RetainedPlaybackCoverBitmapCache
import moe.ouom.neriplayer.util.media.foundOriginalCover
import moe.ouom.neriplayer.util.media.readsOriginalCover
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds

private const val NowPlayingCoverImageCrossfadeMs = 220
private const val NowPlayingCoverFrameCacheLimit = 3
private const val NowPlayingCoverNullGraceMs = 500L

internal data class NowPlayingCoverFrame(
    val coverUrl: String,
    val cacheKey: String?,
    val decodedBitmap: ImageBitmap? = null,
    val ownerSongKey: String? = null,
    /**
     * 令牌让同一首歌重新进入时的异步图片请求彼此隔离
     */
    val requestToken: Any = Unit,
    /** 位图按多大的显示边长解码，未知时为 null，低于当前封面边长的帧会在后台换成清晰帧 */
    val decodedTargetPx: Int? = null,
    /** 还没解码时表示原图可能在哪里；已经解码的帧带着它，说明落盘的只是缩略图，要更清楚得去那里取 */
    val original: EmbeddedCoverOriginal? = null
)

internal data class NowPlayingCoverRequest(
    val frame: NowPlayingCoverFrame,
    val songKey: String?,
    /**
     * 每次重新进入同一封面时使用新的令牌, 防止旧的 Coil 回调污染新请求
     */
    val requestToken: Any = Unit
)

internal enum class NowPlayingCoverPreviewAttempt {
    OPENED,
    UNAVAILABLE,
    IGNORED
}

internal data class NowPlayingCoverPresentation(
    val requestedCover: NowPlayingCoverRequest?,
    val failedRequest: NowPlayingCoverRequest?,
    val currentDisplayedFrame: NowPlayingCoverFrame?,
    val visibleFrame: NowPlayingCoverFrame?,
    val animateVisibleFrame: Boolean
)

private data class NowPlayingCoverInputKey(
    val songKey: String?,
    val request: NowPlayingCoverRequest?
)

private data class NowPlayingCoverGraceKey(
    val input: NowPlayingCoverInputKey,
    val failedRequest: NowPlayingCoverRequest?,
    val retainedFrame: NowPlayingCoverFrame
)

internal class NowPlayingCoverOwner(
    private val scope: CoroutineScope,
    private val nullGraceMs: Long = NowPlayingCoverNullGraceMs,
    private val decodeContext: CoroutineContext = Dispatchers.Default
) {
    private val decodedFramesBySongKey = mutableStateMapOf<String, NowPlayingCoverFrame>()
    private var latestRequest: NowPlayingCoverRequest? = null
    private var latestAliases: List<String> = emptyList()
    private var previousVisibleFrame by mutableStateOf<NowPlayingCoverFrame?>(null)
    private var failedCoverRequest by mutableStateOf<NowPlayingCoverRequest?>(null)
    private var clearedInput by mutableStateOf<NowPlayingCoverInputKey?>(null)
    private var graceKey: NowPlayingCoverGraceKey? = null
    private var graceJob: Job? = null
    private val retainedFrameToken = Any()
    private var previewSessionKey: String? = null
    private var previewOpen by mutableStateOf(false)
    private var composedRequestInput: NowPlayingCoverRequestInput? = null
    private var composedRequest: NowPlayingCoverRequest? = null
    private var turnedFrame: NowPlayingCoverFrame? = null
    var displayedFrame by mutableStateOf<NowPlayingCoverFrame?>(null)
        private set

    /** 封面跟着手指换过几次，每次都从新的那张重新画起 */
    var turns by mutableIntStateOf(0)
        private set

    val cachedSongKeys: Set<String> get() = decodedFramesBySongKey.keys.toSet()
    val currentFailedRequest: NowPlayingCoverRequest?
        get() = failedCoverRequest?.takeIf { shouldHandleNowPlayingCoverError(it, latestRequest) }

    /** 封面大图正盖着整个播放页，后面的东西一点也看不到 */
    var previewShown by mutableStateOf(false)
        private set

    @Composable
    fun FollowPreview() = DisposableEffect(this) {
        previewShown = true
        onDispose { previewShown = false }
    }

    fun previewOpenFor(sessionKey: String?): Boolean =
        previewOpen && previewSessionKey == sessionKey

    fun openPreview(sessionKey: String?, coverUrl: String?): Boolean {
        if (coverUrl.isNullOrBlank()) return false
        previewSessionKey = sessionKey
        previewOpen = true
        return true
    }

    fun tryOpenPreview(
        song: SongItem?,
        longPress: Boolean,
        sessionKey: String?,
        coverUrl: String?
    ): NowPlayingCoverPreviewAttempt {
        val allowed = if (longPress) shouldOpenNowPlayingCoverPreviewOnLongPress(song)
        else shouldOpenNowPlayingCoverPreviewOnTap(song)
        if (!allowed) return NowPlayingCoverPreviewAttempt.IGNORED
        return if (openPreview(sessionKey, coverUrl)) NowPlayingCoverPreviewAttempt.OPENED
        else NowPlayingCoverPreviewAttempt.UNAVAILABLE
    }

    fun openPreviewOrNotify(
        song: SongItem?,
        longPress: Boolean,
        sessionKey: String?,
        coverUrl: String?,
        onUnavailable: () -> Unit
    ) {
        if (tryOpenPreview(song, longPress, sessionKey, coverUrl) ==
            NowPlayingCoverPreviewAttempt.UNAVAILABLE) onUnavailable()
    }

    fun closePreview() {
        previewOpen = false
    }

    fun downloadPreviewAction(onDownload: () -> Unit): () -> Unit = {
        closePreview()
        onDownload()
    }

    fun onPreviewSessionChanged(sessionKey: String?) {
        if (previewOpen && previewSessionKey != sessionKey) closePreview()
    }

    fun visiblePreviewUrl(sessionKey: String?, coverUrl: String?): String? =
        coverUrl?.takeIf { previewOpenFor(sessionKey) && it.isNotBlank() }

    /** 画面上这张封面还有更清楚的原图时，大图预览也从那里取。切回来的歌直接用留着的帧，不会再经过 [displayedFrame] */
    fun originalOf(coverUrl: String): EmbeddedCoverOriginal? =
        (listOfNotNull(previousVisibleFrame) + decodedFrames()).firstOrNull { it.coverUrl == coverUrl }?.original

    fun requestFor(input: NowPlayingCoverRequestInput): NowPlayingCoverRequest? {
        if (input != composedRequestInput) {
            composedRequestInput = input
            composedRequest = newRequest(
                input.coverUrl.takeUnless { input.clearCover }, input.songKey, input.cacheKey, input.original
            )
            if (input.clearCover) clearRestoredArtwork(input.songKey)
        }
        return composedRequest
    }

    private fun clearRestoredArtwork(songKey: String?) {
        displayedFrame = null
        failedCoverRequest = null
        decodedFramesBySongKey.entries.removeAll { (_, frame) -> frame.ownerSongKey == songKey }
        clearedInput = NowPlayingCoverInputKey(songKey, null)
        closePreview()
    }

    fun newRequest(
        coverUrl: String?,
        songKey: String?,
        coverCacheKey: String?,
        original: EmbeddedCoverOriginal? = null
    ): NowPlayingCoverRequest? {
        cancelGraceClear()
        val request = buildNowPlayingCoverRequest(coverUrl, songKey, coverCacheKey, Any(), original)
        latestRequest = request
        return request
    }

    fun presentation(
        request: NowPlayingCoverRequest?,
        songKey: String?,
        songKeyAliases: List<String>,
        fallbackFrame: NowPlayingCoverFrame? = displayedFrame
    ): NowPlayingCoverPresentation {
        val aliases = normalizedCoverAliases(songKey, songKeyAliases)
        val failed = currentFailureFor(request)
        val frames = displayedCoverFrames(aliases, request?.frame, fallbackFrame)
        latestAliases = aliases
        return buildPresentation(request, songKey, failed, frames)
    }

    private fun currentFailureFor(request: NowPlayingCoverRequest?): NowPlayingCoverRequest? =
        failedCoverRequest?.takeIf { shouldHandleNowPlayingCoverError(it, request) }

    private data class DisplayedCoverFrames(
        val cached: NowPlayingCoverFrame?,
        val current: NowPlayingCoverFrame?
    )

    private fun displayedCoverFrames(
        aliases: List<String>, requestedFrame: NowPlayingCoverFrame?, fallbackFrame: NowPlayingCoverFrame?
    ): DisplayedCoverFrames {
        val cached = cachedFrame(aliases, requestedFrame)
        // 版本键变化时先沿用同一封面已解码的清晰帧，不退回 512 交接副本再变清晰
        val retained = previousVersionFrame(aliases, requestedFrame) ?: retainedBitmapFrame(aliases, requestedFrame)
        return DisplayedCoverFrames(cached, cached ?: retained ?: fallbackFrame)
    }

    private fun buildPresentation(
        request: NowPlayingCoverRequest?,
        songKey: String?,
        failed: NowPlayingCoverRequest?,
        frames: DisplayedCoverFrames
    ): NowPlayingCoverPresentation {
        val visible = resolveNowPlayingVisibleCoverFrame(
            displayedFrame = frames.current,
            requestedFrame = request?.frame,
            hasCurrentSong = shouldKeepNowPlayingCoverVisible(songKey, frames.current, request?.frame),
            cachedFrame = frames.cached,
            failedRequest = failed,
            clearRetainedFrame = clearedInput == NowPlayingCoverInputKey(songKey, request)
        )
        return NowPlayingCoverPresentation(
            request, failed, frames.current, visible,
            shouldAnimateNowPlayingCoverFrame(previousVisibleFrame, visible)
        )
    }

    fun onPresented(songKey: String?, presentation: NowPlayingCoverPresentation) {
        if (previousVisibleFrame != presentation.visibleFrame) {
            previousVisibleFrame = presentation.visibleFrame
        }
        scheduleRetainedFrameClear(songKey, presentation)
    }

    fun publishDecodedFrame(
        request: NowPlayingCoverRequest,
        frame: NowPlayingCoverFrame,
        handoff: NowPlayingCoverHandoff? =
            frame.decodedBitmap?.let { NowPlayingCoverHandoff(it, frame.decodedTargetPx) }
    ) {
        if (!shouldCommitNowPlayingCoverRequest(request, latestRequest)) return
        cancelGraceClear()
        displayedFrame = frame
        failedCoverRequest = null
        clearedInput = null
        cacheDecodedFrame(request, frame, handoff)
    }

    private fun cacheDecodedFrame(
        request: NowPlayingCoverRequest,
        frame: NowPlayingCoverFrame,
        handoff: NowPlayingCoverHandoff?
    ) {
        val keys = resolveNowPlayingCoverCacheKeys(request.songKey, latestRequest?.songKey, latestAliases)
        keys.forEach { key ->
            decodedFramesBySongKey[key] = frame
            handoff?.let {
                RetainedPlaybackCoverBitmapCache.put(
                    key, frame.coverUrl, frame.cacheKey, it.bitmap, it.decodedTargetPx, frame.original
                )
            }
        }
        trimDecodedFrames(current = keys)
    }

    /** 这个集合不按放入的先后排，不能把刚放进来的 [current] 当成最旧的删掉，否则画面会退回小尺寸的交接副本 */
    private fun trimDecodedFrames(current: List<String>) {
        while (decodedFramesBySongKey.size > NowPlayingCoverFrameCacheLimit) {
            val otherKey = decodedFramesBySongKey.keys.firstOrNull { it !in current } ?: break
            decodedFramesBySongKey.remove(otherKey)
        }
    }

    /** 换到提前备好的那首歌。封面已经跟着手指过来了，不用再从旧的渐变过去；没备好时先放占位图 */
    fun turnTo(songKey: String, cover: PreparedCover?) {
        turns++
        turnedFrame = cover?.frame
        decodedFramesBySongKey.clear()
        // 没备好时也要放掉上一首的，不然新歌的封面取不到时，那张大图会一直占着
        displayedFrame = null
        if (cover != null) adopt(songKey, cover)
    }

    /** 换了歌，但封面没有滑过来：照常从旧的渐变过去，备好的那张直接拿来用，不用再解码一遍 */
    fun adopt(songKey: String, cover: PreparedCover) {
        displayedFrame = cover.frame
        clearedInput = null
        decodedFramesBySongKey[songKey] = cover.frame
        trimDecodedFrames(current = listOf(songKey))
        cover.handoff?.let {
            RetainedPlaybackCoverBitmapCache.put(
                songKey, cover.frame.coverUrl, cover.frame.cacheKey, it.bitmap, it.decodedTargetPx, cover.frame.original
            )
        }
    }

    /** 主封面换走以后，旧的那张留给旁边 */
    fun preparedCover(songKey: String): PreparedCover? =
        decodedFramesBySongKey[songKey]?.takeIf { it.decodedBitmap != null }?.let { PreparedCover(it, null) }

    fun turnedFrameOf(songKey: String?): NowPlayingCoverFrame? = turnedFrame?.takeIf { it.ownerSongKey == songKey }

    /** [readsOriginal] 说明没读成的是音频里的原图。缩略图照样留着，这次打开就不再去读了 */
    fun rejectDecodedFrame(
        frame: NowPlayingCoverFrame, failedRequest: NowPlayingCoverRequest?, readsOriginal: Boolean = false
    ) {
        if (!shouldHandleNowPlayingCoverError(failedRequest, latestRequest)) return
        if (!readsOriginal && hasDecodedFrameFor(frame)) return
        cancelGraceClear()
        failedCoverRequest = failedRequest
        // 请求失败时保留当前可见帧, 等停止播放后的宽限期再清理
        decodedFramesBySongKey.entries.removeAll { (_, cachedFrame) ->
            shouldRemoveFailedPendingFrame(cachedFrame, frame)
        }
    }

    private fun shouldRemoveFailedPendingFrame(
        cachedFrame: NowPlayingCoverFrame, failedFrame: NowPlayingCoverFrame
    ): Boolean = cachedFrame.decodedBitmap == null &&
        sameNowPlayingCoverRequestFrame(cachedFrame, failedFrame)

    private fun hasDecodedFrameFor(frame: NowPlayingCoverFrame): Boolean =
        decodedFrames().any { it.decodedBitmap != null && sameNowPlayingCoverRequestFrame(it, frame) }

    fun completeDecodedFrame(
        request: NowPlayingCoverRequest,
        frame: NowPlayingCoverFrame,
        state: AsyncImagePainter.State.Success,
        sizePx: Int
    ) {
        if (!shouldCommitNowPlayingCoverRequest(request, latestRequest)) return
        val displayPx = nowPlayingCoverDisplayTargetPx(sizePx)
        val foundOriginal = state.result.foundOriginalCover
        val source = nowPlayingCoverSourceBitmap(state.result.drawable, displayPx)
        // 缩放复制会落在展开动画里，放到后台；回到主线程后由发布入口重新校验最新请求
        scope.launch {
            val decoded = source?.let { withContext(decodeContext) { decodeNowPlayingCover(frame, it, displayPx, foundOriginal) } }
            publishDecodedResult(request, frame, decoded)
        }
    }

    private fun publishDecodedResult(
        request: NowPlayingCoverRequest,
        frame: NowPlayingCoverFrame,
        decoded: NowPlayingDecodedCover?
    ) {
        when {
            decoded == null -> rejectDecodedFrame(frame, request)
            hasSharperNowPlayingCoverFrame(decodedFrames(), frame, decoded.targetPx) -> Unit
            else -> publishDecodedFrame(
                request,
                frame.copy(
                    decodedBitmap = decoded.display, decodedTargetPx = decoded.targetPx, original = decoded.original
                ),
                decoded.handoff
            )
        }
    }

    private fun decodedFrames(): List<NowPlayingCoverFrame> =
        listOfNotNull(displayedFrame).plus(decodedFramesBySongKey.values)

    fun completeVisibleFrame(
        request: NowPlayingCoverRequest?,
        frame: NowPlayingCoverFrame,
        state: AsyncImagePainter.State.Success,
        sizePx: Int
    ) {
        val activeRequest = request ?: return
        completeMatchingVisibleFrame(activeRequest, frame, state, sizePx)
    }

    private fun completeMatchingVisibleFrame(
        request: NowPlayingCoverRequest,
        frame: NowPlayingCoverFrame,
        state: AsyncImagePainter.State.Success,
        sizePx: Int
    ) {
        if (request.frame == frame) completeDecodedFrame(request, frame, state, sizePx)
    }

    fun rejectVisibleFrame(request: NowPlayingCoverRequest?, frame: NowPlayingCoverFrame) {
        val activeRequest = request ?: return
        rejectMatchingVisibleFrame(activeRequest, frame)
    }

    private fun rejectMatchingVisibleFrame(request: NowPlayingCoverRequest, frame: NowPlayingCoverFrame) {
        if (request.frame == frame) rejectDecodedFrame(frame, request)
    }

    private fun cachedFrame(
        aliases: List<String>,
        requestedFrame: NowPlayingCoverFrame?
    ): NowPlayingCoverFrame? = decodedAliasFrames(aliases)
        .firstOrNull { isNowPlayingCachedCoverFrameCompatible(it, requestedFrame) }

    private fun previousVersionFrame(
        aliases: List<String>,
        requestedFrame: NowPlayingCoverFrame?
    ): NowPlayingCoverFrame? = decodedAliasFrames(aliases)
        .firstOrNull { isNowPlayingRetainedCoverFrameCompatible(it, requestedFrame) }

    private fun decodedAliasFrames(aliases: List<String>): Sequence<NowPlayingCoverFrame> =
        aliases.asSequence().mapNotNull(decodedFramesBySongKey::get)

    private fun retainedBitmapFrame(
        aliases: List<String>,
        requestedFrame: NowPlayingCoverFrame?
    ): NowPlayingCoverFrame? {
        val sharedEntry = findSharedRetainedFrame(aliases, requestedFrame) ?: return null
        return frameFromRetainedEntry(sharedEntry, requestedFrame)
            .takeIf { isNowPlayingRetainedCoverFrameCompatible(it, requestedFrame) }
    }

    private fun findSharedRetainedFrame(
        aliases: List<String>, requestedFrame: NowPlayingCoverFrame?
    ): RetainedPlaybackCoverBitmap? =
        requestedFrame?.let { RetainedPlaybackCoverBitmapCache.getExact(it.ownerSongKey, it.coverUrl) }
            ?: aliases.asSequence()
                .mapNotNull(RetainedPlaybackCoverBitmapCache::getLatestForOwner)
                .firstOrNull()

    private fun frameFromRetainedEntry(
        entry: RetainedPlaybackCoverBitmap,
        requestedFrame: NowPlayingCoverFrame?
    ): NowPlayingCoverFrame = NowPlayingCoverFrame(
        coverUrl = entry.coverUrl,
        cacheKey = entry.cacheKey,
        decodedBitmap = entry.bitmap,
        ownerSongKey = entry.ownerKey,
        requestToken = retainedRequestToken(requestedFrame),
        decodedTargetPx = entry.decodedTargetPx,
        original = entry.original
    )

    private fun retainedRequestToken(requestedFrame: NowPlayingCoverFrame?): Any =
        if (requestedFrame == null) retainedFrameToken else requestedFrame.requestToken

    private fun scheduleRetainedFrameClear(songKey: String?, presentation: NowPlayingCoverPresentation) {
        val input = NowPlayingCoverInputKey(songKey, presentation.requestedCover)
        val candidate = graceCandidate(input, presentation)
        if (candidate == graceKey) return
        cancelGraceClear()
        graceKey = candidate
        if (candidate != null && clearedInput != input) {
            graceJob = scope.launch {
                delay(nullGraceMs.milliseconds)
                clearRetainedFrameIfCurrent(candidate)
            }
        }
    }

    private fun graceCandidate(
        input: NowPlayingCoverInputKey,
        presentation: NowPlayingCoverPresentation
    ): NowPlayingCoverGraceKey? {
        if (input.songKey != null || input.request != null) return null
        val retained = presentation.currentDisplayedFrame ?: return null
        return NowPlayingCoverGraceKey(input, presentation.failedRequest, retained)
    }

    private fun clearRetainedFrameIfCurrent(candidate: NowPlayingCoverGraceKey) {
        if (candidate != graceKey) return
        clearRetainedFrame(candidate)
    }

    private fun clearRetainedFrame(candidate: NowPlayingCoverGraceKey) {
        // 宽限 Job 只为没有歌曲和请求的帧创建, 新请求会取消它
        clearedInput = candidate.input
        displayedFrame = null
        decodedFramesBySongKey.entries.removeAll { (_, frame) -> frame == candidate.retainedFrame }
    }

    private fun cancelGraceClear() {
        graceJob?.cancel()
        graceJob = null
        graceKey = null
    }

    fun close() {
        cancelGraceClear()
    }
}

@Composable
internal fun rememberNowPlayingCoverOwner(): NowPlayingCoverOwner {
    val scope = rememberCoroutineScope()
    val owner = remember(scope) { NowPlayingCoverOwner(scope) }
    DisposableEffect(owner) { onDispose(owner::close) }
    return owner
}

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
        val vinyl = LocalVinylPlayer.current
        // 「经典唱片」里封面只是中间的标签，照标签的大小取就够清楚了
        val requestSizePx = with(density) { (coverSize * vinyl.coverFraction()).roundToPx().coerceAtLeast(256) }
        val sharedCoverFlight = LocalSharedCoverFlight.current
        val playbackRequested by LocalNowPlayingPlaybackSource.current.collectPlaybackRequested()
        val restScale by animateFloatAsState(
            targetValue = nowPlayingCoverRestScale(
                playing = playbackRequested,
                wideLandscape = viewport.wideLandscape,
                clean = NeriDesign.isClean && vinyl == null
            ),
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 260f),
            label = "now_playing_cover_rest_scale"
        )
        // the source badge rides with the artwork, so it hides while the artwork flies
        val resting: GraphicsLayerScope.() -> Unit = {
            // 封面飞走时唱片留在原地，只有中间的标签跟着走
            alpha = if (vinyl == null) nowPlayingCoverArtworkAlpha(sharedCoverFlight) else 1f
            scaleX = restScale
            scaleY = restScale
        }
        NowPlayingCoverStage(
            owner, source.songKey, song, NowPlayingCoverLoading(offlineMode, requestSizePx),
            sideRoom = ((maxWidth - coverSize) / 2).takeIf { viewport.wideLandscape },
            resting = resting,
            flight = coverFlight,
            modifier = Modifier.align(Alignment.Center).size(coverSize)
        ) { placement ->
            Box(modifier = Modifier.fillMaxSize().then(placement.card)) {
                NowPlayingCoverPanelImage(
                    owner = owner,
                    content = NowPlayingCoverPanelImageContent(source, offlineMode, requestSizePx, placement.effect),
                    preview = NowPlayingCoverPanelPreview(song, previewSessionKey, onPreviewUnavailable),
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    coverFlight = coverFlight
                )
                NowPlayingCoverSourceBadge(
                    showSourceBadge, animateSourceBadge, playbackSourceType,
                    Modifier.align(Alignment.BottomEnd).padding(10.dp).then(placement.badge), coverFlight
                )
            }
        }
    }
}

private data class NowPlayingCoverPanelImageContent(
    val source: NowPlayingCoverSource,
    val offlineMode: Boolean,
    val requestSizePx: Int,
    val effect: Modifier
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
    NowPlayingCoverInteractiveImage(owner, content, preview, sharedModifier, coverFlight)
}

@Composable
private fun NowPlayingCoverInteractiveImage(
    owner: NowPlayingCoverOwner,
    content: NowPlayingCoverPanelImageContent,
    preview: NowPlayingCoverPanelPreview,
    endpoint: Modifier,
    coverFlight: NowPlayingLyricsCoverFlight?
) {
    val source = content.source
    NowPlayingCoverMount(
        surfaceColor = coverSurfaceColor(source.coverUrl, MaterialTheme.colorScheme.primaryContainer),
        onTap = preview.song?.let { preview.action(owner, source.coverUrl, longPress = false) },
        onLongPress = preview.action(owner, source.coverUrl, longPress = true),
        endpoint = endpoint,
        flight = coverFlight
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
            modifier = Modifier.fillMaxSize().then(content.effect),
            clearCover = source.clearCover,
            original = source.original
        )
    }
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
    OpenWantedCover(coverUrl) { owner.openPreview(previewSessionKey, coverUrl) }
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
    owner.FollowPreview()
    NowPlayingCoverPreviewDialog(
        coverUrl = visibleUrl,
        songName = songName,
        offlineMode = offlineMode,
        onDownload = owner.downloadPreviewAction(onDownload),
        onDismiss = owner::closePreview,
        original = owner.originalOf(visibleUrl)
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
    clearCover: Boolean = false,
    original: EmbeddedCoverOriginal? = null
) {
    val presentation = rememberNowPlayingCoverPresentation(
        owner, NowPlayingCoverRequestInput(coverUrl, songKey, coverCacheKey, clearCover, original), songKeyAliases
    )
    NowPlayingCoverSurface(
        owner, presentation, context, coverRequestSizePx, offlineMode,
        contentDescription, modifier
    )
}

@Composable
private fun rememberNowPlayingCoverPresentation(
    owner: NowPlayingCoverOwner,
    input: NowPlayingCoverRequestInput,
    songKeyAliases: List<String>
): NowPlayingCoverPresentation {
    val songKey = input.songKey
    val request = owner.requestFor(input)
    // 封面页重建时只从当前歌曲恢复，留在页面内切歌时才保留交接帧
    var surfaceFrame by remember(owner, owner.turns) { mutableStateOf(owner.turnedFrameOf(songKey)) }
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
    modifier: Modifier,
    flight: NowPlayingLyricsCoverFlight? = null
) {
    val request = owner.requestFor(
        NowPlayingCoverRequestInput(source.coverUrl, source.songKey, source.cacheKey, source.clearCover, source.original)
    )
    // 滑着换过歌以后，上一首的封面不能再拿来顶替
    var surfaceFrame by remember(owner, owner.turns) { mutableStateOf<NowPlayingCoverFrame?>(null) }
    val presentation = owner.presentation(
        request, source.songKey, source.songKeyAliases, fallbackFrame = surfaceFrame
    )
    val animateVisibleFrame = shouldAnimateNowPlayingCoverFrame(surfaceFrame, presentation.visibleFrame)
    // 被动层只维护自己的渐变，不与新挂载的端点争写 owner 的上一帧
    SideEffect { surfaceFrame = presentation.visibleFrame }
    Box(modifier = modifier) {
        key(owner.turns) {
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
                    NowPlayingCoverPlaceholder(flight)
                }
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
        key(owner.turns) {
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
    if (owner.turns > 0) NowPlayingCoverPlaceholder()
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
    if (!shouldPreloadNowPlayingCover(request, presentation.failedRequest, presentation.visibleFrame, sizePx)) return
    // 画面上已经是这张封面的缩略图了，这次直接去取原图
    val original = originalBehindNowPlayingCover(request.frame, presentation.visibleFrame, sizePx)
    NowPlayingCoverPreloadKeyed(owner, request, NowPlayingCoverImageInput(context, request.frame, sizePx, offlineMode, original))
}

@Composable
private fun NowPlayingCoverPreloadKeyed(
    owner: NowPlayingCoverOwner,
    request: NowPlayingCoverRequest,
    input: NowPlayingCoverImageInput
) {
    NowPlayingCoverKeyedPreloadImage(owner, request, rememberNowPlayingCoverImageRequest(input), input.sizePx)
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
        onError = { state ->
            owner.rejectDecodedFrame(request.frame, request, readsOriginal = state.result.request.readsOriginalCover)
        }
    )
}

private data class NowPlayingCoverImageInput(
    val context: Context,
    val frame: NowPlayingCoverFrame,
    val sizePx: Int,
    val offlineMode: Boolean,
    val original: EmbeddedCoverOriginal? = null
)

@Composable
private fun rememberNowPlayingCoverImageRequest(input: NowPlayingCoverImageInput): ImageRequest =
    remember(input) {
        nowPlayingCoverImageRequest(input.context, input.frame, input.sizePx, input.offlineMode, input.original)
    }
