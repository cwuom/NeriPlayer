package moe.ouom.neriplayer.ui.screen.recognition

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.platform.recognition.session.RecognitionPhase
import moe.ouom.neriplayer.platform.recognition.session.Soundprint
import moe.ouom.neriplayer.platform.recognition.session.SoundprintRing
import moe.ouom.neriplayer.ui.animation.LocalUnderFullPlayer
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val NANOS_PER_SECOND = 1_000_000_000f

private const val GLOW_STEPS = 128f

/** 圈散开之后就看不见了，再过这么久可以不画 */
private const val HIDDEN_AFTER_SECONDS = 1.2f

/** 一圈声纹此刻的样子。[tick] 每帧变一次，只在绘制时读，页面不会跟着重组 */
internal class RingMotion(val ring: SoundprintRing, private val frame: MutableLongState) {
    private val level = mutableFloatStateOf(0f)

    /** 声浪的大小，分成一百多档。安静时不变，背后整页的柔光就不用每帧重画 */
    val glow: Float get() = level.floatValue

    fun tick(): Long = frame.longValue

    fun advance(seconds: Float, phase: RecognitionPhase, sound: Soundprint) {
        ring.advance(seconds, phase, sound)
        level.floatValue = (ring.pulse * GLOW_STEPS).roundToInt() / GLOW_STEPS
    }
}

@Composable
internal fun rememberRingMotion(phase: RecognitionPhase, soundprint: StateFlow<Soundprint>, found: Boolean): RingMotion {
    val frame = remember { mutableLongStateOf(0L) }
    val motion = remember { RingMotion(SoundprintRing(), frame) }
    val covered = LocalUnderFullPlayer.current?.value == true
    LaunchedEffect(phase, found, soundprint, covered) {
        // 系统关掉动画时，不转圈也不呼吸，停在这一步的样子上；听的时候声纹是内容，照样要画
        if (phase != RecognitionPhase.LISTENING && coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            repeat(40) { motion.advance(0.05f, phase, soundprint.value) }
            frame.longValue++
            return@LaunchedEffect
        }
        var last = 0L
        var elapsed = 0f
        // 圈散开了，或者播放页盖上来了，等看不见以后就不用再逐帧算
        while (!found && !covered || elapsed < HIDDEN_AFTER_SECONDS) withInfiniteAnimationFrameNanos { now ->
            val step = if (last == 0L) 0f else (now - last) / NANOS_PER_SECOND
            motion.advance(step, phase, soundprint.value)
            elapsed += step
            last = now
            frame.longValue = now
        }
    }
    return motion
}

/** 从听歌的样子（0）变成认出来的样子（1）；打开时略微冲过头再回来，像真的弹了出来 */
@Composable
internal fun animateOpening(found: Boolean): State<Float> = animateFloatAsState(
    targetValue = if (found) 1f else 0f,
    animationSpec = if (found) NeriMotion.spring(dampingRatio = 0.72f, stiffness = 190f) else NeriMotion.smooth(),
    label = "song-recognition-opening"
)

private const val ARRIVAL_MS = 1_000
private const val ARRIVAL_DELAY_MS = 120f
private const val ARRIVAL_STAGGER_MS = 55f
private const val ARRIVAL_EACH_MS = 460f

/** 结果一行接一行升上来的总进度，0 到 1 */
@Composable
internal fun rememberArrival(): State<Float> {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(ARRIVAL_MS, easing = LinearEasing)) }
    return progress.asState()
}

/** 第 [order] 个到场，只在绘制时读进度 */
internal fun Modifier.arriving(order: Int, arrival: State<Float>): Modifier = graphicsLayer {
    val shown = arrivalOf(order, arrival.value)
    alpha = shown
    translationY = (1 - shown) * 26.dp.toPx()
}

internal fun arrivalOf(order: Int, progress: Float): Float {
    // 列表很长时，后面的几行一起上来
    val start = ARRIVAL_DELAY_MS + ARRIVAL_STAGGER_MS * order.coerceAtMost(7)
    return NeriMotion.EmphasizedDecelerate.transform(((progress * ARRIVAL_MS - start) / ARRIVAL_EACH_MS).coerceIn(0f, 1f))
}
