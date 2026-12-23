package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.Coil
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeck
import moe.ouom.neriplayer.ui.playback.gesture.coverCard
import moe.ouom.neriplayer.ui.playback.gesture.coverDrag
import moe.ouom.neriplayer.ui.playback.gesture.rememberCoverDeck
import moe.ouom.neriplayer.ui.playback.visual.mod.modCoverEffect
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl

/** 播放页刚打开、歌刚换过来时先忙正事，过这么久再备前后两首的封面 */
private const val PREPARE_DELAY_MILLIS = 350L

/** 前后各看几首。松手以后歌还没换过来时又拖了一次，才会用到第二首 */
private const val REACH = 2

/** 拖动多远时角标完全隐去，单位是张 */
private const val BADGE_GONE = 0.25f

/** 和一首歌隔着几首的是哪一首。单独拿界面出来测试时换成假的队列 */
internal val LocalSongBeside = staticCompositionLocalOf<(SongItem, Int) -> SongItem?> { PlayerScriptPort::songBeside }

/** 封面怎么取。前后几首和正在放的用同样的边长，换过来时直接接上，不用再解码一遍 */
internal data class NowPlayingCoverLoading(val offlineMode: Boolean, val sizePx: Int)

/** 提前解码好的一张封面 */
internal class PreparedCover(val frame: NowPlayingCoverFrame, val handoff: NowPlayingCoverHandoff?)

/** 交给封面本身的三样：摆在哪里、角标怎样隐去、模组加在封面图上的效果 */
internal class NowPlayingCoverPlacement(val card: Modifier, val badge: Modifier, val effect: Modifier)

/**
 * 放封面的地方
 *
 * 平时只有 [content] 一张。有模组要拖动封面或者改换歌的过渡时，前后几首的封面也备在两边，一起按 [CoverDeck] 移动
 *
 * [sideRoom] 是封面两侧最多能露出多宽，null 时露到屏幕边缘；[resting] 是封面停着时自己的缩放，前后几张跟着一样
 */
@Composable
internal fun NowPlayingCoverStage(
    owner: NowPlayingCoverOwner,
    songKey: String?,
    song: SongItem?,
    loading: NowPlayingCoverLoading,
    sideRoom: Dp?,
    resting: GraphicsLayerScope.() -> Unit,
    modifier: Modifier,
    content: @Composable BoxScope.(NowPlayingCoverPlacement) -> Unit
) {
    val deck = rememberCoverDeck()
    val effect = modCoverEffect()
    Box(if (deck == null || sideRoom == null) modifier else modifier.clipSides(sideRoom)) {
        val base = if (deck == null) 0 else SideCovers(deck, owner, SongOnStage.of(song, songKey), loading, resting, effect)
        content(
            NowPlayingCoverPlacement(
                card = (if (deck == null) Modifier else Modifier.coverDrag(deck).coverCard(deck, base)).graphicsLayer(resting),
                badge = if (deck == null) Modifier else Modifier.graphicsLayer {
                    alpha = (1f - abs(base - deck.scroll) / BADGE_GONE).coerceIn(0f, 1f)
                },
                effect = effect
            )
        )
    }
}

/** 封面上下不裁，不然投影会缺一截 */
private fun Modifier.clipSides(room: Dp): Modifier = drawWithContent {
    val margin = room.toPx()
    clipRect(-margin, -size.height, size.width + margin, size.height * 2f) { this@drawWithContent.drawContent() }
}

private data class SongOnStage(val song: SongItem, val key: String) {
    companion object {
        fun of(song: SongItem?, key: String?): SongOnStage? = if (song == null || key == null) null else SongOnStage(song, key)
    }
}

/** 画前后几首的封面，返回正在放的那张排在第几 */
@Composable
private fun BoxScope.SideCovers(
    deck: CoverDeck,
    owner: NowPlayingCoverOwner,
    current: SongOnStage?,
    loading: NowPlayingCoverLoading,
    resting: GraphicsLayerScope.() -> Unit,
    effect: Modifier
): Int {
    val around = rememberSongsAround(current)
    val base = deck.place(current?.key) { around[it]?.key }
    val shelf = remember(owner) { NowPlayingCoverShelf(owner) }
    shelf.turn(base, current)
    LaunchedEffect(deck, base, deck.target) { deck.follow() }
    val shown = (minOf(base, deck.target) - 1..maxOf(base, deck.target) + 1).filter { it != base && abs(it - base) <= REACH }
        .associateWith { index -> shelf.left(index).takeIf { deck.moving } ?: around[index - base] }
    SideEffect { shelf.keepOnly(shown.values.mapNotNullTo(HashSet()) { it?.key }) }
    for ((index, song) in shown) key(index) {
        if (song != null) PrepareCover(shelf, song, loading, now = deck.moving)
        // 那一边没有歌时什么也不画。有歌但还不知道是哪一首时先放一张占位的
        if (song != null || deck.canStep(index > base)) {
            SideCover(song?.let { shelf[it.key] }, Modifier.matchParentSize().coverCard(deck, index).graphicsLayer(resting), effect)
        }
    }
    return base
}

/** 键是隔着几首。队列和播放方式变了才重新找 */
@Composable
private fun rememberSongsAround(current: SongOnStage?): Map<Int, SongOnStage?> {
    val source = LocalNowPlayingPlaybackSource.current
    val beside = LocalSongBeside.current
    val queue by source.currentQueueFlow.collectAsStateWithLifecycle()
    val repeat by source.repeatModeFlow.collectAsStateWithLifecycle()
    val shuffled by source.shuffleModeFlow.collectAsStateWithLifecycle()
    return remember(current, beside, queue, repeat, shuffled) {
        if (current == null) emptyMap() else (-REACH..REACH).filter { it != 0 }.associateWith { distance ->
            beside(current.song, distance)?.let { SongOnStage.of(it, it.playbackVisualKeyAliases().firstOrNull()) }
        }
    }
}

/** 备好的封面。只留眼前这几首的，离开播放页就全部放掉 */
@Stable
private class NowPlayingCoverShelf(private val owner: NowPlayingCoverOwner) {
    private val covers = mutableStateMapOf<String, PreparedCover>()
    private var base = 0
    private var current: SongOnStage? = null
    private var leaving: Pair<Int, SongOnStage>? = null

    operator fun get(key: String): PreparedCover? = covers[key]

    /** 刚离开中间的那张还在往外走，这时它仍是原来那首歌，不管队列里现在怎么排 */
    fun left(index: Int): SongOnStage? = leaving?.takeIf { it.first == index }?.second

    /** 正在放的那张换到了 [base] 上：旧的封面留给旁边，新的封面交给主封面 */
    fun turn(base: Int, song: SongOnStage?) {
        val before = current
        if (base != this.base && song != null) {
            leaving = before?.let { this.base to it }
            before?.let { left -> owner.preparedCover(left.key)?.let { covers[left.key] = it } }
            owner.turnTo(song.key, covers[song.key])
        }
        this.base = base
        current = song
    }

    fun keepOnly(keys: Set<String>) {
        covers.keys.retainAll(keys)
    }

    fun put(key: String, cover: PreparedCover) {
        covers[key] = cover
    }
}

@Composable
private fun PrepareCover(shelf: NowPlayingCoverShelf, song: SongOnStage, loading: NowPlayingCoverLoading, now: Boolean) {
    val context = LocalContext.current
    val coverUrl = rememberSongDisplayCoverUrl(song.song)
    LaunchedEffect(shelf, song.key, coverUrl, loading) {
        val ready = shelf[song.key]?.frame
        if (coverUrl == null || ready?.coverUrl == coverUrl && ready.decodedTargetPx == nowPlayingCoverDisplayTargetPx(loading.sizePx)) return@LaunchedEffect
        if (!now) delay(PREPARE_DELAY_MILLIS.milliseconds)
        prepareCover(context, song, coverUrl, loading)?.let { shelf.put(song.key, it) }
    }
}

private suspend fun prepareCover(context: Context, song: SongOnStage, coverUrl: String, loading: NowPlayingCoverLoading): PreparedCover? {
    val source = buildNowPlayingCoverSource(
        coverUrl, song.key, listOf(song.key), GlobalDownloadManager.downloadPresenceVersion.value,
        LocalAssetInvalidationBus.rootGenerationFlow.value, LocalAssetInvalidationBus.currentSongRevision(song.song.stableKey()), song.song
    )
    val frame = buildNowPlayingCoverRequest(source.coverUrl, song.key, source.cacheKey)?.frame ?: return null
    val request = nowPlayingCoverImageRequest(context, frame, loading.sizePx, loading.offlineMode)
    val drawable = Coil.imageLoader(context).execute(request).drawable ?: return null
    val targetPx = nowPlayingCoverDisplayTargetPx(loading.sizePx)
    val bitmap = nowPlayingCoverSourceBitmap(drawable, targetPx) ?: return null
    val decoded = withContext(Dispatchers.Default) { decodeNowPlayingCover(bitmap, targetPx) } ?: return null
    return PreparedCover(frame.copy(decodedBitmap = decoded.display, decodedTargetPx = decoded.targetPx), decoded.handoff)
}

/** 旁边的一张，只看不点。读屏时跳过，歌名已经在别处了 */
@Composable
private fun SideCover(cover: PreparedCover?, modifier: Modifier, effect: Modifier) {
    Box(
        modifier.clearAndSetSemantics {}
            .nowPlayingCoverSurface(RoundedCornerShape(NowPlayingCoverCornerRadius), MaterialTheme.colorScheme.primaryContainer)
    ) {
        Box(Modifier.fillMaxSize().then(effect)) {
            val bitmap = cover?.frame?.decodedBitmap
            if (bitmap == null) NowPlayingCoverPlaceholder() else NowPlayingCoverBitmap(bitmap, null)
        }
    }
}
