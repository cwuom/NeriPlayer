package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.spatial.SPATIAL_STRENGTH_DB
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.formatSignedDb
import moe.ouom.neriplayer.ui.theme.NeriMotion

internal const val SPATIAL_STAGE_TAG = "spatial_stage"

private val STAGE_WIDTH = 340.dp
private val TOKEN = 54.dp

/** 手指停下来以前，隔这么久才真的改一次，正在放的歌跟得上 */
private const val LISTEN_EVERY_MS = 120L

/** 正按着的声音，和手指把它带到了哪里 */
@Stable
internal class StageHand {
    var part by mutableStateOf<StagePart?>(null)
        private set
    var spot by mutableStateOf(StageSpot(0f, 0f))
        private set

    /** 松手以后，下面那行字还说着刚才那个 */
    var last by mutableStateOf<StagePart?>(null)
        private set

    /** 按下去以后真的挪过。只是碰一下的，不能把存着的吸到别处去 */
    var moved by mutableStateOf(false)
        private set

    fun hold(part: StagePart, at: StageSpot) {
        this.part = part
        last = part
        spot = at
        moved = false
    }

    fun move(to: StageSpot) {
        spot = to
        moved = true
    }

    /** 挪到的地方，松手就停在这里；没在挪时为空 */
    fun settled(): Pair<StagePart, StageSpot>? = part?.takeIf { moved }?.let { it to it.settled(spot) }

    fun release() {
        part = null
    }
}

/**
 * 从头顶往下看：人坐在中间，乐器围着他。绕着人转是方向，离得近就响，左右两边一起动
 *
 * 同样的事下面的滑块都能做，所以这张图不念给读屏听
 */
@Composable
internal fun SpatialStage(taste: SpatialTaste, whole: Boolean, enabled: Boolean, change: ((SpatialTaste) -> SpatialTaste) -> Unit) {
    val hand = remember { StageHand() }
    val latest by rememberUpdatedState(change)
    LaunchedEffect(hand) {
        snapshotFlow { hand.settled() }.filterNotNull().conflate().collect {
            // 等的那一会儿里可能已经松手，最后停在哪里已经存好了，不能再用旧的盖掉
            val (part, spot) = hand.settled() ?: return@collect
            latest { it.with(part, spot) }
            delay(LISTEN_EVERY_MS)
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val shade by animateFloatAsState(if (enabled || whole) 1f else 0.38f, NeriMotion.smooth(), label = "stage")
        BoxWithConstraints(
            Modifier.padding(horizontal = 16.dp).widthIn(max = STAGE_WIDTH).fillMaxWidth().aspectRatio(1f).alpha(shade).clearAndSetSemantics { testTag = SPATIAL_STAGE_TAG },
            contentAlignment = Alignment.Center
        ) {
            val reach = (maxWidth - TOKEN) / 2
            StagePicture(reach)
            StageEdges()
            Crossfade(whole, Modifier.fillMaxSize(), label = "stage parts") { plain ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (plain) {
                        PlainSides(reach)
                    } else {
                        for (part in StagePart.entries) StageTokens(part, taste, reach, enabled, hand, latest)
                    }
                }
            }
        }
        if (!whole) StageWords(hand, taste)
    }
}

@Composable
private fun StageWords(hand: StageHand, taste: SpatialTaste) {
    val part = hand.last
    val words = if (part == null) {
        stringResource(CoreCommonR.string.spatial_stage_hint)
    } else {
        val spot = hand.settled()?.takeIf { it.first == part }?.second ?: taste.spotOf(part)
        listOfNotNull(stringResource(part.title), part.sideOf(spot)?.let { stringResource(it) }, formatSignedDb(spot.level)).joinToString(" · ")
    }
    Text(words, Modifier.padding(horizontal = 16.dp).clearAndSetSemantics {}, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
}

/** 左右原样铺开时只有两个声道 */
@Composable
private fun PlainSides(reach: Dp) {
    val spot = SpatialTaste().spotOf(StagePart.DRUMS)
    val at = StagePart.DRUMS.home
    val (fill, ink) = StagePart.DRUMS.colors()
    Token(stringResource(CoreCommonR.string.spatial_stage_left), fill, ink, Modifier.placed(-1, { spot.angle }, { at }, reach))
    Token(stringResource(CoreCommonR.string.spatial_stage_right), fill, ink, Modifier.placed(1, { spot.angle }, { at }, reach))
}

/** 人声最显眼；乐器跟着主色，鼓和贝斯是深浅两种灰，叠在背景上也分得清 */
@Composable
private fun StagePart.colors(): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    return when (this) {
        StagePart.VOICE -> colors.primary to colors.onPrimary
        StagePart.OTHERS -> colors.primaryContainer to colors.onPrimaryContainer
        StagePart.DRUMS -> lerp(colors.surface, colors.onSurface, 0.22f) to colors.onSurface
        StagePart.BASS -> lerp(colors.surface, colors.onSurface, 0.11f) to colors.onSurface
    }
}

@Composable
private fun StageTokens(part: StagePart, taste: SpatialTaste, reach: Dp, enabled: Boolean, hand: StageHand, change: ((SpatialTaste) -> SpatialTaste) -> Unit) {
    val held = hand.part == part
    val spot = if (held) hand.spot else taste.spotOf(part)
    // 跟着手指时不能慢半拍；松手、拨滑块、换耳机时才滑过去
    val angle by animateFloatAsState(spot.angle, if (held) snap() else NeriMotion.smooth(), label = "angle")
    val level by animateFloatAsState(spot.level, if (held) snap() else NeriMotion.smooth(), label = "level")
    val pressed by animateFloatAsState(if (held) 1.1f else 1f, NeriMotion.snappy(), label = "pressed")
    val now by rememberUpdatedState(taste)
    val latest by rememberUpdatedState(change)
    val context = LocalContext.current
    val tick = { context.performHapticFeedback(HapticFeedbackEffect.Tick) }
    val whole = with(LocalDensity.current) { reach.toPx() }
    val (fill, ink) = part.colors()
    for (side in if (part.turns) listOf(-1, 1) else listOf(1)) {
        Token(
            stringResource(part.title), fill, ink,
            Modifier
                .placed(side, { angle }, { part.distanceAt(level) }, reach)
                .then(if (enabled) Modifier.dragged(StageDrag(part, side, hand, { now.spotOf(part) }, tick) { to -> latest { it.with(part, to) } }, whole) else Modifier)
                .graphicsLayer {
                    val size = (0.86f + (level + SPATIAL_STRENGTH_DB) / (2 * SPATIAL_STRENGTH_DB) * 0.28f) * pressed
                    scaleX = size
                    scaleY = size
                }
        )
    }
}

private fun Modifier.placed(side: Int, angle: () -> Float, distance: () -> Float, reach: Dp): Modifier = offset {
    val turned = Math.toRadians(angle().toDouble())
    val far = distance() * reach.toPx()
    IntOffset((side * sin(turned) * far).roundToInt(), (-cos(turned) * far).roundToInt())
}

/** 一根手指拖着 [side] 那边的 [part]，另一边跟着动 */
private class StageDrag(
    private val part: StagePart, private val side: Int, private val hand: StageHand,
    private val now: () -> StageSpot, private val tick: () -> Unit, private val change: (StageSpot) -> Unit
) {
    private var finger = Offset.Zero
    private var level = 0f

    fun start() {
        val from = now()
        val turned = Math.toRadians(from.angle.toDouble())
        val far = part.distanceAt(from.level)
        finger = Offset((side * sin(turned) * far).toFloat(), (-cos(turned) * far).toFloat())
        level = from.level
        hand.hold(part, from)
    }

    /** [by] 以最外面那一圈的半径为 1 */
    fun move(by: Offset) {
        if (by == Offset.Zero) return
        finger += by
        // 拖过了正前方就停在那里，不会跳到对面去
        hand.move(part.spotAt((finger.x * side).coerceAtLeast(0f), finger.y))
        val settled = part.settled(hand.spot).level
        if (settled == 0f && level != 0f) tick()
        level = settled
    }

    fun end() {
        hand.settled()?.let { change(it.second) }
    }

    fun release() = hand.release()
}

/** 按下去就跟着手指，不用先拖出一段才动 */
private fun Modifier.dragged(held: StageDrag, whole: Float): Modifier = pointerInput(whole) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        held.start()
        try {
            val lifted = drag(down.id) { touch ->
                held.move(touch.positionChange() / whole)
                touch.consume()
            }
            if (lifted) held.end()
        } finally {
            held.release()
        }
    }
}

@Composable
private fun Token(words: String, fill: Color, ink: Color, modifier: Modifier) {
    Box(modifier.size(TOKEN).background(fill, CircleShape), contentAlignment = Alignment.Center) {
        Text(words, color = ink, style = fitted(words, TOKEN - 5.dp), textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** 圆圈装不下最长的那个词时把字缩小，不然一个词会从中间断开 */
@Composable
private fun fitted(words: String, room: Dp): TextStyle {
    val style = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val most = with(LocalDensity.current) { room.toPx() }
    return remember(words, style, most, measurer) {
        val widest = words.split(' ').maxOf { measurer.measure(it, style, maxLines = 1).size.width }
        if (widest <= most) style else style.copy(fontSize = style.fontSize * (most / widest), letterSpacing = 0.sp)
    }
}

@Composable
private fun BoxScope.StageEdges() {
    val style = MaterialTheme.typography.labelSmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Text(stringResource(CoreCommonR.string.spatial_stage_front), Modifier.align(Alignment.TopCenter), color, style = style)
    Text(stringResource(CoreCommonR.string.spatial_stage_behind), Modifier.align(Alignment.BottomCenter), color, style = style)
}

@Composable
private fun StagePicture(reach: Dp) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val body = MaterialTheme.colorScheme.onSurfaceVariant
    val cans = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxSize()) {
        for (ring in RINGS) drawCircle(line, reach.toPx() * ring, style = Stroke(1.dp.toPx()))
        drawListener(reach.toPx() / 160f, body, cans)
    }
}

private val RINGS = listOf(0.38f, 0.74f, 1f)

/** 戴着耳机的人，鼻子朝前。[unit] 是图上最外圈半径的一百六十分之一 */
private fun DrawScope.drawListener(unit: Float, body: Color, cans: Color) {
    fun at(x: Float, y: Float) = Offset(center.x + x * unit, center.y + y * unit)
    drawOval(body.copy(alpha = 0.35f), at(-33f, -3f), Size(66f * unit, 28f * unit))
    drawPath(
        Path().apply {
            moveTo(at(-7f, -14f).x, at(-7f, -14f).y)
            lineTo(at(0f, -26f).x, at(0f, -26f).y)
            lineTo(at(7f, -14f).x, at(7f, -14f).y)
            close()
        },
        body
    )
    drawCircle(body, 17f * unit, center)
    drawArc(cans, 180f, 180f, false, at(-18f, -18f), Size(36f * unit, 36f * unit), style = Stroke(4f * unit, cap = StrokeCap.Round))
    for (ear in listOf(-18f, 18f)) drawLine(cans, at(ear, -4f), at(ear, 5f), 7f * unit, StrokeCap.Round)
}
