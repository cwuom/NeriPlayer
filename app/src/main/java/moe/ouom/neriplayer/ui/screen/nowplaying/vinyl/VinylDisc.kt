package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import android.animation.ValueAnimator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.sharedCoverTarget
import moe.ouom.neriplayer.ui.component.playback.rememberDelayedPlaybackWaiting
import moe.ouom.neriplayer.ui.component.playback.resolvePlaybackWaiting
import moe.ouom.neriplayer.ui.effect.rememberSystemPowerPressure
import moe.ouom.neriplayer.ui.playback.gesture.CoverDeck
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.collectPlaybackRequested
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingCoverCornerRadius
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingCoverFrame
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingLyricsCoverFlight
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.nowPlayingCoverSurface

/** 中间那张封面占唱片直径的多少 */
internal const val VINYL_LABEL_FRACTION = 0.64f

/** 封面占整个封面区域的多少，不是「经典唱片」样式时占满 */
internal fun VinylPlayer?.coverFraction(): Float = if (this == null) 1f else VINYL_LABEL_FRACTION

/** 声槽从这里到这里，以半径为 1 */
private const val GROOVES_START = 0.70f
private const val GROOVES_END = 0.968f

/** 一张唱片上两首歌之间的空白 */
private val TrackGaps = listOf(0.785f, 0.893f)

private val VinylBlack = Color(0xFF111113)

/** 唱片滑过一张的距离时标签滚过的角度，像真的在桌面上滚 */
private const val ROLL_DEGREES = 70f

/** 封面大图打开以后唱片再转多久。大图淡入时还看得见后面，刚开始放的歌也要先转到全速，关掉时才接得上 */
private const val COVERED_TURN_MILLIS = 1_500L

/**
 * 这一页上的一排唱片，正在放的排在第 [base] 张。[deck] 是 null 时只有这一张，不会移动
 *
 * [covered] 说的是整页有没有被封面大图盖住
 */
internal class VinylRow(private val deck: CoverDeck?, private val base: Int, val covered: () -> Boolean = { false }) {
    /** 手指拖着，或者正滑向另一张 */
    val sliding: Boolean get() = deck?.moving == true

    /** 标签因为左右移动多转了多少。只能在图层里读 */
    fun roll(index: Int = base): Float = if (deck == null) 0f else (index - deck.scroll) * ROLL_DEGREES
}

internal val LocalVinylRow = compositionLocalOf { VinylRow(null, 0) }

/** 唱片本身带一点点封面的颜色，近看才看得出来 */
@Composable
private fun vinylColor(): Color = lerp(VinylBlack, MaterialTheme.colorScheme.primary, 0.05f)

/** 大封面摆在哪里：平时是一张圆角卡片，「经典唱片」样式里是唱片中间的标签 */
@Composable
internal fun NowPlayingCoverMount(
    surfaceColor: Color,
    onTap: (() -> Unit)?,
    onLongPress: () -> Unit,
    endpoint: Modifier,
    flight: NowPlayingLyricsCoverFlight?,
    cover: @Composable BoxScope.() -> Unit
) {
    val vinyl = LocalVinylPlayer.current
    if (vinyl != null) return VinylDisc(vinyl, vinyl.onTap ?: onTap, onLongPress, endpoint, flight, cover)
    NowPlayingCoverFrame(
        surfaceColor = surfaceColor,
        onTap = onTap,
        onLongPress = onLongPress,
        modifier = Modifier.fillMaxSize().then(endpoint).sharedCoverTarget(NowPlayingCoverCornerRadius),
        content = cover
    )
}

/** 正在放的这张唱片。[endpoint] 接在标签上，封面飞去别处时唱片留在原地 */
@Composable
private fun VinylDisc(
    vinyl: VinylPlayer,
    onTap: (() -> Unit)?,
    onLongPress: () -> Unit,
    endpoint: Modifier,
    flight: NowPlayingLyricsCoverFlight?,
    cover: @Composable BoxScope.() -> Unit
) {
    val row = LocalVinylRow.current
    val spin = vinyl.spin
    val flying = rememberVinylFlying(flight)
    val turning = rememberVinylTurning(row, flight)
    LaunchedEffect(spin, row, turning, flying) { if (flying) spin.halt() else spin.runWhileSeen(turning, row.covered) }
    val roll = rememberVinylRoll(row, flight)
    val tapLabel = if (vinyl.onTap == null) null else stringResource(CoreCommonR.string.lyrics_title)
    NowPlayingCoverFrame(vinylColor(), onTap, onLongPress, Modifier.fillMaxSize(), CircleShape, tapLabel) {
        VinylGrooves()
        VinylLabel({ spin.angle + roll() }, endpoint.sharedCoverTarget(NowPlayingCoverCornerRadius) { spin.flightTurn(roll()) }, cover)
        VinylLabelRim()
    }
}

/** 被盖住以后过一会儿就停在原地，露出来再从那里接着转。要停下的那一段本来就很短，照常走完 */
private suspend fun VinylSpin.runWhileSeen(turning: Boolean, covered: () -> Boolean) {
    if (!turning) return run(turning = false)
    snapshotFlow(covered).collectLatest { hidden ->
        if (hidden) withTimeoutOrNull(COVERED_TURN_MILLIS.milliseconds) { run(turning = true) } else run(turning = true)
    }
}

/** 唱片还在滑的时候就可能去看歌词或者关掉播放页，封面要从现在的角度飞走，所以也告诉 [flight] */
@Composable
private fun rememberVinylRoll(row: VinylRow, flight: NowPlayingLyricsCoverFlight?): () -> Float {
    val current by rememberUpdatedState(row)
    val roll = remember { { current.roll() } }
    DisposableEffect(flight, roll) {
        flight?.vinylRoll = roll
        onDispose { if (flight?.vinylRoll === roll) flight.vinylRoll = null }
    }
    return roll
}

/** 旁边的一张，只看不点 */
@Composable
internal fun VinylSideDisc(turn: () -> Float, modifier: Modifier, cover: @Composable BoxScope.() -> Unit) {
    Box(modifier.nowPlayingCoverSurface(CircleShape, vinylColor())) {
        VinylGrooves()
        VinylLabel(turn, Modifier, cover)
        VinylLabelRim()
    }
}

/** 正在播放，没有被拖着，封面也没有在别处飞 */
@Composable
private fun rememberVinylPlaying(row: VinylRow, flight: NowPlayingLyricsCoverFlight?): Boolean {
    val heard = rememberVinylHeard()
    val flying = rememberVinylFlying(flight)
    return heard && !row.sliding && !flying
}

/** 出声了唱片才起转。转起来以后卡一小会儿照样转，卡久了、播放键变成等待圈时停下来 */
@Composable
private fun rememberVinylHeard(): Boolean {
    val source = LocalNowPlayingPlaybackSource.current
    val requested by source.collectPlaybackRequested()
    val playing by source.isPlayingFlow.collectAsStateWithLifecycle()
    val usbPreparing by source.usbExclusivePlaybackPreparingFlow.collectAsStateWithLifecycle()
    val waiting = resolvePlaybackWaiting(requested, playing, usbPreparing)
    val stuck = rememberDelayedPlaybackWaiting(waiting)
    val sound = requested && !waiting
    var started by remember { mutableStateOf(sound) }
    LaunchedEffect(requested, sound) { started = requested && (started || sound) }
    return sound || requested && started && !stuck
}

/** 封面正飞向小播放条或歌词页，或者从那边回来 */
@Composable
private fun rememberVinylFlying(flight: NowPlayingLyricsCoverFlight?): Boolean {
    val parent = LocalSharedCoverFlight.current
    val flying by remember(flight, parent) {
        derivedStateOf { parent?.linked == true || parent?.hidesCovers == true || flight?.hidesEndpoints == true }
    }
    return flying
}

/** 省电或者系统关了动画时唱片不转，唱臂仍会放下，看得出在播放 */
@Composable
private fun rememberVinylTurning(row: VinylRow, flight: NowPlayingLyricsCoverFlight?): Boolean =
    rememberVinylPlaying(row, flight) && !rememberSystemPowerPressure().reduceOptionalEffects && ValueAnimator.areAnimatorsEnabled()

@Composable
private fun BoxScope.VinylLabel(turn: () -> Float, modifier: Modifier, cover: @Composable BoxScope.() -> Unit) {
    Box(Modifier.align(Alignment.Center).fillMaxSize(VINYL_LABEL_FRACTION).then(modifier)) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                rotationZ = turn()
                shape = CircleShape
                clip = true
            },
            content = cover
        )
    }
}

/** 唱片上不会动的部分。单独留一层，标签每转一下都不用重画 */
@Composable
private fun BoxScope.VinylGrooves() {
    val hub = vinylColor()
    Spacer(
        Modifier.matchParentSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
            val radius = size.minDimension / 2f
            val pitch = (1.7.dp.toPx()).coerceAtLeast(1.5f)
            val sheen = Brush.sweepGradient(*VinylSheen, center = Offset(size.width / 2f, size.height / 2f))
            onDrawBehind {
                drawGrooves(radius, pitch)
                drawCircle(sheen, radius)
                // 封面飞走以后看得到标签下面，那里是平的，不反光
                drawCircle(hub, radius * VINYL_LABEL_FRACTION)
                drawVinylEdges(radius)
            }
        }
    )
}

private fun DrawScope.drawGrooves(radius: Float, pitch: Float) {
    val first = radius * GROOVES_START
    val count = ((radius * GROOVES_END - first) / pitch).toInt()
    repeat(count) { index ->
        val at = first + index * pitch
        // 深浅不一才像刻出来的，每次画都一样
        val depth = 0.030f + 0.034f * ((index * 37 % 11) / 10f)
        drawCircle(Color.White.copy(alpha = depth), at, style = Stroke(pitch * 0.42f))
    }
    TrackGaps.forEach { gap -> drawCircle(Color.Black.copy(alpha = 0.55f), radius * gap, style = Stroke(pitch * 1.9f)) }
}

private fun DrawScope.drawVinylEdges(radius: Float) {
    val hair = 1.dp.toPx()
    drawCircle(Color.Black.copy(alpha = 0.45f), radius * 0.978f, style = Stroke(hair * 1.4f))
    drawCircle(Color.White.copy(alpha = 0.13f), radius - hair / 2f, style = Stroke(hair))
}

/** 光从左上角来，在唱片上对着分成两片，中间各有一道更亮的 */
private val VinylSheen: Array<Pair<Float, Color>> = sheenStops(
    listOf(SheenPeak(48f, 34f, 0.10f), SheenPeak(228f, 40f, 0.17f), SheenPeak(318f, 16f, 0.035f), SheenPeak(138f, 16f, 0.035f))
)

private class SheenPeak(val degrees: Float, val spread: Float, val strength: Float)

private fun sheenStops(peaks: List<SheenPeak>): Array<Pair<Float, Color>> = Array(SHEEN_STOPS + 1) { stop ->
    val degrees = stop * 360f / SHEEN_STOPS
    val light = peaks.sumOf { peak ->
        val away = abs((degrees - peak.degrees + 540f) % 360f - 180f) / peak.spread
        if (away >= 1f) 0.0 else (peak.strength * (1f - away) * (1f - away) * (1f + 2f * away)).toDouble()
    }
    stop / SHEEN_STOPS.toFloat() to Color.White.copy(alpha = light.toFloat())
}

private const val SHEEN_STOPS = 72

/** 标签压在唱片上的那条边 */
@Composable
private fun BoxScope.VinylLabelRim() {
    Spacer(
        Modifier.matchParentSize().drawWithCache {
            val label = size.minDimension / 2f * VINYL_LABEL_FRACTION
            val hair = 1.dp.toPx()
            onDrawBehind {
                drawCircle(Color.Black.copy(alpha = 0.55f), label + hair * 0.9f, style = Stroke(hair * 2.2f))
                drawCircle(Color.White.copy(alpha = 0.10f), label + hair * 2.5f, style = Stroke(hair * 0.8f))
            }
        }
    )
}

/** 压在唱片上的唱臂，唱片滑走时先抬起来 */
@Composable
internal fun BoxScope.VinylArmOnStage(vinyl: VinylPlayer, row: VinylRow, flight: NowPlayingLyricsCoverFlight?) =
    VinylTonearm(vinyl.arm, rememberVinylPlaying(row, flight), vinylArmColors())

@Composable
private fun vinylArmColors(): VinylArmColors =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.4f) VinylArmLight else VinylArmDark

/** 设置里的小图。和播放页画的是同一张唱片，只是不会动 */
@Composable
internal fun VinylMock(label: Color, modifier: Modifier) {
    Box(modifier) {
        Box(Modifier.matchParentSize().clip(CircleShape).background(vinylColor())) {
            VinylGrooves()
            VinylLabel({ 0f }, Modifier) { Box(Modifier.matchParentSize().background(label)) }
            VinylLabelRim()
        }
        VinylArmPicture({ vinylArmAngleAt(0.3f) }, { 0f }, vinylArmColors())
    }
}
