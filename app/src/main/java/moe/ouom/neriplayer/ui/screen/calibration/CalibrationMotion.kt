package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.MotionDurationScale
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.calibration.CalibrationPhase
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadphoneCalibrationState

private const val NANOS_PER_SECOND = 1_000_000_000.0

/** 一段放多久，和核心那边的间隔一样 */
internal const val STEP_SECONDS = 1.25

/** 画面上的那几样东西此刻的样子，全都只在绘制时读，动起来不会让页面重组 */
@Stable
internal class CalibrationMotion {
    /** 左耳机从飘着（0）到贴住麦克风（1） */
    val dock = Animatable(0f)

    /** 手机的外框从手机（0）长成卡片（1） */
    val open = Animatable(0f)

    /** 曲线从原来的样子（0）压到平（1） */
    val fix = Animatable(0f)

    /** 正在传的声波有多明显 */
    val sounding = Animatable(0f)

    /** 最新那条曲线画到哪了 */
    val drawn = Animatable(1f)

    /** 没停过的时间，飘动用它 */
    val seconds = mutableDoubleStateOf(0.0)

    /** 正放到第几段，跟着真正的进度走，但每帧都在动 */
    val step = mutableFloatStateOf(0f)

    fun advance(elapsed: Double, target: Float, running: Boolean) {
        seconds.doubleValue += elapsed
        if (!running) return
        val moved = step.floatValue + (elapsed / STEP_SECONDS).toFloat()
        val apart = target - moved
        // 真正的进度一小块一小块地来，差得不多就慢慢靠过去，看不出来在追
        step.floatValue = if (abs(apart) > 0.5f) target else moved + apart * (elapsed * 3).coerceAtMost(1.0).toFloat()
    }
}

@Composable
internal fun rememberCalibrationMotion(state: HeadphoneCalibrationState, position: StateFlow<Float>, curves: Int): CalibrationMotion {
    val motion = remember { CalibrationMotion().apply { if (state.phase == CalibrationPhase.DONE) step.floatValue = 1f } }
    LaunchedEffect(state.phase, position) {
        var last = 0L
        // 结果出来以后画面是静止的，不用再逐帧画
        while (state.phase != CalibrationPhase.DONE) withInfiniteAnimationFrameNanos { now ->
            val elapsed = if (last == 0L) 0.0 else (now - last) / NANOS_PER_SECOND
            last = now
            motion.advance(elapsed, position.value, state.phase == CalibrationPhase.MEASURING)
        }
    }
    LaunchedEffect(state.phase) {
        when (state.phase) {
            CalibrationPhase.READY -> motion.show()
            CalibrationPhase.MEASURING -> motion.listen()
            CalibrationPhase.DONE -> motion.reveal()
        }
    }
    LaunchedEffect(state.comparing) {
        if (state.phase == CalibrationPhase.DONE && motion.open.value > 0.9f) motion.fix.animateTo(if (state.comparing) 0f else 1f, NeriMotion.smooth())
    }
    LaunchedEffect(curves) {
        if (curves == 0) return@LaunchedEffect
        motion.drawn.snapTo(0f)
        motion.drawn.animateTo(1f, tween(DRAW_MS, easing = NeriMotion.SmoothInOut))
    }
    return motion
}

private const val DRAW_MS = 900
private const val AWAY_MS = 1_300L
private const val DOCKED_MS = 2_400L

/** 一遍遍演示：摘下来的左耳机，贴到手机底部 */
private suspend fun CalibrationMotion.show() = coroutineScope {
    launch { open.animateTo(0f, NeriMotion.smooth()) }
    launch { sounding.animateTo(0f, tween(200)) }
    step.floatValue = 0f
    if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
        dock.snapTo(1f)
        return@coroutineScope
    }
    while (true) {
        dock.animateTo(0f, NeriMotion.spring(dampingRatio = 0.9f, stiffness = 60f))
        delay(AWAY_MS)
        // 吸上去时略微过头再回来，像磁铁
        dock.animateTo(1f, NeriMotion.spring(dampingRatio = 0.66f, stiffness = 150f))
        delay(DOCKED_MS)
    }
}

private suspend fun CalibrationMotion.listen() = coroutineScope {
    launch { open.animateTo(0f, NeriMotion.smooth()) }
    fix.snapTo(0f)
    step.floatValue = 0f
    dock.animateTo(1f, NeriMotion.spring(dampingRatio = 0.66f, stiffness = 190f))
    sounding.animateTo(1f, tween(300, easing = LinearEasing))
}

/** 耳机落下去，手机长成卡片；看清原来有多不平，再把它压平 */
private suspend fun CalibrationMotion.reveal() = coroutineScope {
    launch { sounding.animateTo(0f, tween(220)) }
    launch { dock.animateTo(0f, tween(420, easing = NeriMotion.EmphasizedAccelerate)) }
    open.animateTo(1f, NeriMotion.spring(dampingRatio = 0.82f, stiffness = 170f))
    delay(HOLD_MS)
    fix.animateTo(1f, NeriMotion.spring(dampingRatio = 0.74f, stiffness = 90f))
}

private const val HOLD_MS = 420L
