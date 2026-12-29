package moe.ouom.neriplayer.ui.screen.recognition

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.recognition.session.SOUNDPRINT_BARS
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState
import moe.ouom.neriplayer.platform.recognition.session.SoundprintRing
import moe.ouom.neriplayer.ui.component.control.ClickableSurface
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.playlist.importer.ImportCover
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.ui.viewmodel.recognition.RecognitionInput

/** 都按画布半边的长度来算，横屏或小窗里整体一起缩小 */
private const val BUTTON_PART = 0.39f
private const val RING_PART = 0.63f
private const val BAR_PART = 0.34f
private const val BAR_WIDTH_PART = 0.021f
private const val COVER_PART = 0.72f

/** 圈往外散开多少 */
private const val RING_SPREAD = 0.42f
private val CoverCorner = 22.dp

/** 舞台两种样子各有多大：听的时候要放下一整圈声纹，认出来之后只剩封面 */
internal class StageSize(val listening: Dp) {
    val button: Dp = listening * BUTTON_PART
    val cover: Dp = listening * COVER_PART
    val found: Dp = cover + 24.dp
}

/**
 * 页面中央的一整块：按钮、声浪和一圈声纹。认出来之后圈散开，按钮长成那首歌的封面。
 *
 * [open] 从 0 到 1，只在排版和绘制时读，动起来不会让页面重组。
 */
@Composable
internal fun RecognitionStage(
    state: SongRecognitionState,
    input: RecognitionInput,
    motion: RingMotion,
    size: StageSize,
    open: () -> Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val nudge = rememberNudge(state)
    Box(
        modifier = modifier
            .layout { measurable, _ ->
                // 圈会画到外面去，舞台自己的高度只管给下面的文字让位
                val whole = size.listening.roundToPx()
                val placeable = measurable.measure(Constraints.fixed(whole, whole))
                val height = lerp(whole.toFloat(), size.found.toPx(), open()).roundToInt()
                layout(whole, height) { placeable.place(0, (height - whole) / 2) }
            }
            .graphicsLayer { translationX = nudge() * 9.dp.toPx() },
        contentAlignment = Alignment.Center
    ) {
        Soundprint(motion, open)
        StageCore(state, input, size, open, onClick)
    }
}

/** 没认出来时轻轻摇一下头 */
@Composable
private fun rememberNudge(state: SongRecognitionState): () -> Float {
    val nudge = remember { Animatable(0f) }
    LaunchedEffect(state.problem) {
        // 摇到一半又点了重试，动画会停在半路，要先回到中间
        nudge.snapTo(0f)
        if (state.problem == null) return@LaunchedEffect
        nudge.animateTo(
            targetValue = 0f,
            animationSpec = keyframes {
                durationMillis = 460
                -1f at 70
                0.85f at 160
                -0.5f at 250
                0.22f at 340
            }
        )
    }
    return { nudge.value }
}

@Composable
private fun Soundprint(motion: RingMotion, open: () -> Float) {
    val color = MaterialTheme.colorScheme.primary
    val directions = remember {
        List(SOUNDPRINT_BARS) { bar ->
            val angle = 2 * PI * bar / SOUNDPRINT_BARS - PI / 2
            Offset(cos(angle).toFloat(), sin(angle).toFloat())
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        motion.tick()
        val opened = open()
        val visible = (1 - opened * 1.7f).coerceIn(0f, 1f)
        if (visible > 0f) {
            drawWave(motion.ring.pulse, color, visible)
            drawBars(motion.ring, directions, color, 1 + RING_SPREAD * opened, visible)
        }
    }
}

/** 按钮背后随声音一鼓一鼓的那一圈，像喇叭的纸盆 */
private fun DrawScope.drawWave(pulse: Float, color: Color, visible: Float) {
    val half = size.minDimension / 2
    val room = RING_PART - BUTTON_PART
    drawCircle(color, radius = half * (BUTTON_PART + room * (0.24f + 0.6f * pulse)), alpha = 0.12f * visible)
    drawCircle(color, radius = half * (BUTTON_PART + room * (0.12f + 0.3f * pulse)), alpha = 0.16f * visible)
}

private fun DrawScope.drawBars(ring: SoundprintRing, directions: List<Offset>, color: Color, spread: Float, visible: Float) {
    val half = size.minDimension / 2
    directions.forEachIndexed { bar, direction ->
        val from = half * RING_PART * spread
        // 长度是零的线在有些系统上画不出两头的圆角
        val until = from + maxOf(half * BAR_PART * ring.heightAt(bar), 0.1f)
        drawLine(
            color = color,
            start = center + direction * from,
            end = center + direction * until,
            strokeWidth = half * BAR_WIDTH_PART,
            cap = StrokeCap.Round,
            alpha = ring.lightAt(bar) * visible
        )
    }
}

@Composable
private fun StageCore(
    state: SongRecognitionState,
    input: RecognitionInput,
    size: StageSize,
    open: () -> Float,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val best = state.songs.firstOrNull()?.song
    // 再听一次时封面要先缩回去，缩完之前还得画着它
    var shown by remember { mutableStateOf(best) }
    if (best != null) shown = best
    val label = when {
        best != null -> stringResource(R.string.song_recognition_play, best.displayName())
        state.running -> stringResource(R.string.song_recognition_stop)
        else -> stringResource(input.startRes())
    }
    ClickableSurface(
        onClick = {
            context.performHapticFeedback(HapticFeedbackEffect.Confirm)
            onClick()
        },
        modifier = Modifier
            .layout { measurable, _ ->
                val side = lerp(size.button.toPx(), size.cover.toPx(), open()).roundToInt()
                val placeable = measurable.measure(Constraints.fixed(side, side))
                layout(side, side) { placeable.place(0, 0) }
            }
            .semantics { contentDescription = label },
        shape = remember(size) { ButtonToCover(size) },
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary
    ) {
        Box(contentAlignment = Alignment.Center) {
            StageGlyph(
                glyph = if (state.running) Icons.Rounded.Stop else input.icon(),
                size = size.button * 0.38f,
                modifier = Modifier.graphicsLayer { alpha = (1 - open() * 5f).coerceIn(0f, 1f) }
            )
            shown?.let { song ->
                StageCover(
                    song = song,
                    size = size.cover,
                    modifier = Modifier.graphicsLayer {
                        // 图标先走，封面再来，两样不叠在一起
                        alpha = (open() * 2.8f - 0.16f).coerceIn(0f, 1f)
                        // 弹过头的那一下图片也要跟着大，不然四边会露出按钮的颜色
                        val beyond = lerp(size.button.toPx(), size.cover.toPx(), maxOf(open(), 1f)) / size.cover.toPx()
                        scaleX = beyond
                        scaleY = beyond
                    }
                )
            }
        }
    }
}

@Composable
private fun StageCover(song: SongItem, size: Dp, modifier: Modifier) {
    // 外面已经在裁圆角了，里面跟着大小撑满
    ImportCover(
        url = rememberSongDisplayCoverUrl(song),
        size = size,
        shape = RectangleShape,
        modifier = modifier
    )
}

@Composable
private fun StageGlyph(glyph: ImageVector, size: Dp, modifier: Modifier) {
    AnimatedContent(
        targetState = glyph,
        transitionSpec = {
            (fadeIn(tween(180, delayMillis = 60)) + scaleIn(NeriMotion.bouncy(), initialScale = 0.5f)) togetherWith
                (fadeOut(tween(110)) + scaleOut(tween(140), targetScale = 0.5f))
        },
        contentAlignment = Alignment.Center,
        label = "song-recognition-glyph",
        modifier = modifier
    ) { Icon(imageVector = it, contentDescription = null, modifier = Modifier.size(size)) }
}

/** 按钮大小时是圆的，长到封面大小时是封面的圆角，中间按大小过渡 */
private class ButtonToCover(private val size: StageSize) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = with(density) {
        val round = this@ButtonToCover.size.button.toPx()
        val square = this@ButtonToCover.size.cover.toPx()
        val grown = ((size.width - round) / (square - round)).coerceIn(0f, 1f)
        val corner = lerp(size.width / 2, CoverCorner.toPx(), grown)
        Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, corner, corner))
    }
}

internal fun RecognitionInput.icon(): ImageVector = when (this) {
    RecognitionInput.MICROPHONE -> Icons.Rounded.Mic
    RecognitionInput.SYSTEM_AUDIO -> Icons.Rounded.GraphicEq
    RecognitionInput.FILE -> Icons.Rounded.AudioFile
}
