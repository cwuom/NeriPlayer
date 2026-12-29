package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.gesture.COVERS_AHEAD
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
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.LocalVinylPlayer
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylArmOnStage
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylMotion
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.LocalVinylRow
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylRow
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.VinylSideDisc

/** 横屏时封面滑到边上，在这么宽的一段里隐去 */
private val SIDE_FADE_WIDTH = 56.dp

/** 封面离开中间多远时两侧淡到底，单位是张 */
private const val SIDE_FADE_FULL = 0.06f

/** 拖动多远时角标完全隐去，单位是张 */
private const val BADGE_GONE = 0.25f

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
        val base = if (deck == null) 0 else SideCovers(deck, owner, rememberSongsAround(song, songKey), loading, resting, effect)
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

/** 画前后几首的封面，返回正在放的那张排在第几 */
@Composable
private fun BoxScope.SideCovers(
    deck: CoverDeck,
    owner: NowPlayingCoverOwner,
    around: Map<Int, SongOnStage>,
    loading: NowPlayingCoverLoading,
    resting: GraphicsLayerScope.() -> Unit,
    effect: Modifier
): Int {
    val base = deck.place(around[0]?.spot) { around[it]?.spot }
    val shelf = remember(owner) { NowPlayingCoverShelf(owner) }
    shelf.turn(base, around[0], loading.targetPx)
    // 停下来了，或者又被抓住了：再往旁边拖会换成谁，只听队列的
    if (!deck.moving || deck.held) shelf.settle()
    LaunchedEffect(deck, base, deck.target) { deck.follow() }
    val beside = (minOf(base, deck.target) - 1..maxOf(base, deck.target) + 1).filter { abs(it - base) <= COVERS_AHEAD }
    val shown = (shelf.leaving.keys + beside).filter { it != base }.associateWith { shelf.leaving[it] ?: around[it - base] }
    SideEffect { shelf.keepOnly(shown.values.mapNotNullTo(HashSet()) { it?.key }) }
    val sideLoading = sideCoverLoading(loading, deck)
    for ((index, song) in shown) key(index) {
        if (song != null) PrepareCover(shelf, song, sideLoading, deck)
        // 那一边没有歌时什么也不画。有歌但还不知道是哪一首时先放一张占位的
        if (song != null || deck.hasSong(index - base)) {
            val cover = song?.let { shelf[it.key] }
            val place = Modifier.matchParentSize().standingCover(deck, index, resting) { cover?.frame?.decodedBitmap }
            SideCover(cover, rememberVinylTurn(deck, index, song?.key), place, Modifier.lit(deck, index).then(effect))
        }
    }
    return base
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
