package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.Coil
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.data.identity.playbackVisualKeyAliases
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeck
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeckStyle
import moe.ouom.neriplayer.ui.playback.gesture.LocalCoverGripped
import moe.ouom.neriplayer.ui.playback.gesture.TurntableMotion
import moe.ouom.neriplayer.ui.playback.gesture.coverCard
import moe.ouom.neriplayer.ui.playback.gesture.coverDrag
import moe.ouom.neriplayer.ui.playback.gesture.coverLight
import moe.ouom.neriplayer.ui.playback.gesture.coverPress
import moe.ouom.neriplayer.ui.playback.gesture.coverThickness
import moe.ouom.neriplayer.ui.playback.gesture.rememberCoverDeck
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalModVisuals
import moe.ouom.neriplayer.ui.playback.visual.mod.modCoverEffect
import moe.ouom.neriplayer.ui.playback.visual.rememberSkippedSongs
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.LocalVinylPlayer
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylArmOnStage
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylMotion
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.LocalVinylRow
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylRow
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylSideDisc
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl

/** 播放页刚打开、歌刚换过来时先忙正事，过这么久再备前后两首的封面 */
private const val PREPARE_DELAY_MILLIS = 350L

/** 前后各看几首。松手以后歌还没换过来时又拖了一次，才会用到第二首 */
private const val REACH = 2

/** 连着切歌时，正在滑出去的最多留这么多张 */
private const val LEAVING_KEPT = 3

/** 横屏时封面滑到边上，在这么宽的一段里隐去 */
private val SIDE_FADE_WIDTH = 56.dp

/** 封面离开中间多远时两侧淡到底，单位是张 */
private const val SIDE_FADE_FULL = 0.06f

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
 * 停着时只看得见 [content] 这一张。前后几首的封面备在两边，左右滑动切歌时一起按 [CoverDeck] 移动。
 * 不能换歌（[LocalCoverSongSwitch] 为 null），也没有模组要管时，就只有这一张
 *
 * [sideRoom] 是封面两侧最多能露出多宽，null 时露到屏幕边缘；[resting] 是封面停着时自己的缩放，前后几张跟着一样
 *
 * 「经典唱片」样式里每张封面都是一张唱片，上面压着一支唱臂，按按钮切歌也滑过去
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
    flight: NowPlayingLyricsCoverFlight? = null,
    content: @Composable BoxScope.(NowPlayingCoverPlacement) -> Unit
) {
    val vinyl = LocalVinylPlayer.current
    val switch = LocalCoverSongSwitch.current
    val shown by rememberUpdatedState(song)
    val motion = if (vinyl == null) TurntableMotion else VinylMotion
    val deck = rememberCoverDeck(remember(switch, motion) { CoverDeckStyle(switch?.steps { shown }, motion) })
    if (vinyl == null) return CoverRow(deck, owner, songKey, song, loading, sideRoom, resting, modifier, content)
    vinyl.spin.turnTo(songKey)
    Box(modifier) {
        CoverRow(deck, owner, songKey, song, loading, sideRoom, resting, Modifier.fillMaxSize(), content)
        VinylArmOnStage(vinyl, remember(deck) { VinylRow(deck, 0) }, flight)
    }
}

@Composable
private fun CoverRow(
    deck: CoverDeck?,
    owner: NowPlayingCoverOwner,
    songKey: String?,
    song: SongItem?,
    loading: NowPlayingCoverLoading,
    sideRoom: Dp?,
    resting: GraphicsLayerScope.() -> Unit,
    modifier: Modifier,
    content: @Composable BoxScope.(NowPlayingCoverPlacement) -> Unit
) {
    val effect = modCoverEffect()
    val sides = when {
        deck == null || sideRoom == null -> Modifier
        // 模组的过渡停着时也可能露出前后两张，边上照原样裁掉
        LocalModVisuals.current?.appearance?.coverMotion != null -> Modifier.clipSides(sideRoom)
        else -> Modifier.fadeSides(sideRoom, deck)
    }
    Box(modifier.then(sides)) {
        val base = if (deck == null) 0 else SideCovers(deck, owner, SongOnStage.of(song, songKey), loading, resting, effect)
        val placement = NowPlayingCoverPlacement(
            card = if (deck == null) Modifier.graphicsLayer(resting) else Modifier.touched(deck).standingCover(deck, base, resting) { owner.displayedFrame?.decodedBitmap },
            badge = if (deck == null) Modifier else Modifier.graphicsLayer {
                alpha = (1f - abs(base - deck.scroll) / BADGE_GONE).coerceIn(0f, 1f)
            },
            effect = if (deck == null) effect else Modifier.lit(deck, base).then(effect)
        )
        CompositionLocalProvider(
            LocalVinylRow provides remember(deck, base) { VinylRow(deck, base) },
            LocalCoverGripped provides (deck?.deep == true && LocalVinylPlayer.current == null)
        ) { content(placement) }
    }
}

/** 手指只归正在放的那张管，旁边的滑到中间盖住它时也一样。唱片上压着唱臂，按着时不歪 */
@Composable
private fun Modifier.touched(deck: CoverDeck): Modifier =
    if (LocalVinylPlayer.current == null) coverDrag(deck).coverPress(deck) else coverDrag(deck)

/** 摆在这一排的第 [index] 张。封面有厚度，唱片是薄的 */
@Composable
private fun Modifier.standingCover(deck: CoverDeck, index: Int, resting: GraphicsLayerScope.() -> Unit, picture: () -> ImageBitmap?): Modifier {
    if (LocalVinylPlayer.current != null) return coverCard(deck, index).graphicsLayer(resting)
    return coverCard(deck, index).graphicsLayer(resting)
        .coverThickness(deck, index, NowPlayingCoverCornerRadius, MaterialTheme.colorScheme.primaryContainer, picture)
}

/** 唱片自己会反光，标签上不用再加 */
@Composable
private fun Modifier.lit(deck: CoverDeck, index: Int): Modifier =
    if (LocalVinylPlayer.current == null) coverLight(deck, index) else this

/** 封面上下不裁，不然投影会缺一截 */
private fun Modifier.clipSides(room: Dp): Modifier = drawWithContent {
    val margin = room.toPx()
    clipRect(-margin, -size.height, size.width + margin, size.height * 2f) { this@drawWithContent.drawContent() }
}

/** 封面滑向两侧时慢慢隐去，不会被齐齐切掉一块。停着时什么也不多画 */
private fun Modifier.fadeSides(room: Dp, deck: CoverDeck): Modifier = drawWithContent {
    val margin = room.toPx()
    val area = Rect(-margin, -size.height, size.width + margin, size.height * 2f)
    val strength = coverSideFade(deck.scroll)
    clipRect(area.left, area.top, area.right, area.bottom) {
        if (strength == 0f) return@clipRect this@drawWithContent.drawContent()
        val canvas = drawContext.canvas
        canvas.saveLayer(area, Paint())
        this@drawWithContent.drawContent()
        val width = SIDE_FADE_WIDTH.toPx() / area.width
        val edge = Color.Black.copy(alpha = 1f - strength)
        val mask = Brush.horizontalGradient(0f to edge, width to Color.Black, 1f - width to Color.Black, 1f to edge, startX = area.left, endX = area.right)
        drawRect(mask, area.topLeft, area.size, blendMode = BlendMode.DstIn)
        canvas.restore()
    }
}

/** 封面在正中间时边上不淡，离开一点点就淡到底，这样开始和停下时都不会突然变样 */
internal fun coverSideFade(scroll: Float): Float = (abs(scroll - scroll.roundToInt()) / SIDE_FADE_FULL).coerceAtMost(1f)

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
    // 停下来了，或者又被抓住了：再往旁边拖会换成谁，只听队列的
    if (!deck.moving || deck.held) shelf.settle()
    LaunchedEffect(deck, base, deck.target) { deck.follow() }
    val beside = (minOf(base, deck.target) - 1..maxOf(base, deck.target) + 1).filter { abs(it - base) <= REACH }
    val shown = (shelf.leaving.keys + beside).filter { it != base }.associateWith { shelf.leaving[it] ?: around[it - base] }
    SideEffect { shelf.keepOnly(shown.values.mapNotNullTo(HashSet()) { it?.key }) }
    val atRest = !deck.moving && deck.target == base
    for ((index, song) in shown) key(index) {
        if (song != null) {
            PrepareCover(shelf, song, loading, now = deck.moving)
            LaunchedEffect(shelf, song.key, atRest) { if (atRest) shelf.dropOriginal(song.key) }
        }
        // 那一边没有歌时什么也不画。有歌但还不知道是哪一首时先放一张占位的
        if (song != null || deck.canStep(index > base)) {
            val cover = song?.let { shelf[it.key] }
            val place = Modifier.matchParentSize().standingCover(deck, index, resting) { cover?.frame?.decodedBitmap }
            SideCover(cover, rememberVinylTurn(deck, index, song?.key), place, Modifier.lit(deck, index).then(effect))
        }
    }
    return base
}

/** 键是隔着几首。队列、播放方式和要跳过的歌变了才重新找 */
@Composable
private fun rememberSongsAround(current: SongOnStage?): Map<Int, SongOnStage?> {
    val source = LocalNowPlayingPlaybackSource.current
    val beside = LocalSongBeside.current
    val queue by source.currentQueueFlow.collectAsStateWithLifecycle()
    val repeat by source.repeatModeFlow.collectAsStateWithLifecycle()
    val shuffled by source.shuffleModeFlow.collectAsStateWithLifecycle()
    return remember(current, beside, queue, repeat, shuffled, rememberSkippedSongs()) {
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

    /** 刚离开中间的还在往外走，这时它们仍是原来那几首歌，不管队列里现在怎么排。连着切歌时不止一张 */
    var leaving = emptyMap<Int, SongOnStage>()
        private set

    operator fun get(key: String): PreparedCover? = covers[key]

    /** 正在放的那张换到了 [base] 上：旧的封面留给旁边，新的封面交给主封面 */
    fun turn(base: Int, song: SongOnStage?) {
        val before = current
        if (base != this.base && song != null) {
            leaving = (if (before == null) leaving else leaving + (this.base to before)).filterKeys { it != base && abs(it - base) <= LEAVING_KEPT }
            before?.let { left -> owner.preparedCover(left.key)?.let { covers[left.key] = it } }
            owner.turnTo(song.key, covers[song.key])
        }
        this.base = base
        current = song
    }

    fun settle() {
        leaving = emptyMap()
    }

    fun keepOnly(keys: Set<String>) {
        covers.keys.retainAll(keys)
    }

    fun put(key: String, cover: PreparedCover) {
        covers[key] = cover
    }

    /** 停稳以后旁边的已经看不见了，不用再占着一整张原图。真的换回来时再取 */
    suspend fun dropOriginal(key: String) {
        val cover = covers[key] ?: return
        val small = withContext(Dispatchers.Default) { cover.frame.withoutOriginalPixels() } ?: return
        if (covers[key] === cover) covers[key] = PreparedCover(small, cover.handoff)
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
        coverUrl, song.key, listOf(song.key),
        LocalAssetInvalidationBus.rootGenerationFlow.value, LocalAssetInvalidationBus.currentSongRevision(song.song.stableKey()), song.song
    )
    val frame = buildNowPlayingCoverRequest(source.coverUrl, song.key, source.cacheKey, original = source.original)?.frame ?: return null
    val request = nowPlayingCoverImageRequest(context, frame, loading.sizePx, loading.offlineMode)
    val drawable = Coil.imageLoader(context).execute(request).drawable ?: return null
    val displayPx = nowPlayingCoverDisplayTargetPx(loading.sizePx)
    val bitmap = nowPlayingCoverSourceBitmap(drawable, displayPx) ?: return null
    // 旁边几首不去音频里取原图，真的换过来了再取，不会一次占着好几张大图
    val decoded = withContext(Dispatchers.Default) { decodeNowPlayingCover(frame, bitmap, displayPx) } ?: return null
    return PreparedCover(
        frame.copy(decodedBitmap = decoded.display, decodedTargetPx = decoded.targetPx, original = decoded.original), decoded.handoff
    )
}

/** 旁边的一张，只看不点。读屏时跳过，歌名已经在别处了 */
@Composable
private fun SideCover(cover: PreparedCover?, vinylTurn: (() -> Float)?, modifier: Modifier, effect: Modifier) {
    val picture: @Composable BoxScope.() -> Unit = {
        Box(Modifier.fillMaxSize().then(effect)) {
            val bitmap = cover?.frame?.decodedBitmap
            if (bitmap == null) NowPlayingCoverPlaceholder() else NowPlayingCoverBitmap(bitmap, null)
        }
    }
    val silent = modifier.clearAndSetSemantics {}
    if (vinylTurn != null) return VinylSideDisc(vinylTurn, silent, picture)
    Box(
        silent.nowPlayingCoverSurface(RoundedCornerShape(NowPlayingCoverCornerRadius), MaterialTheme.colorScheme.primaryContainer),
        content = picture
    )
}

/** 旁边那张唱片的标签朝着哪个方向，不是「经典唱片」样式时返回 null */
@Composable
private fun rememberVinylTurn(deck: CoverDeck, index: Int, song: String?): (() -> Float)? {
    val spin = LocalVinylPlayer.current?.spin ?: return null
    return remember(spin, deck, index, song) {
        val row = VinylRow(deck, index)
        val turn: () -> Float = { spin.angleBeside(song) + row.roll() }
        turn
    }
}
