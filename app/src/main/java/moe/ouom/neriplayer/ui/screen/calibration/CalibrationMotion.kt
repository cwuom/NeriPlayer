package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.MotionDurationScale
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationHint
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationRound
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

    /** 贴着手机边缘滑的时候是 1，这时耳机画得小一些 */
    val sliding = Animatable(0f)

    /** 滑到了哪里，见 [CalibrationGeometry.edgeAt] */
    val edge = Animatable(0f)

    /** 圆环有多明显，和找到以后的对勾画了多少 */
    val ring = Animatable(0f)
    val found = Animatable(0f)

    /** 圆环有多满 */
    val near = mutableFloatStateOf(0f)

    /** 正在传的声波有多明显 */
    val sounding = Animatable(0f)

    /** 屏幕上一行行的曲线有多明显。进度里一直留着上一次的曲线，没在量的时候不能画出来 */
    val rows = Animatable(0f)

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

    /** 圆环紧跟着手，只抹掉一点抖动 */
    fun approach(elapsed: Double, target: Float) {
        near.floatValue += (target - near.floatValue) * (elapsed * 16).coerceAtMost(1.0).toFloat()
    }

    /** 演示的时候没有声音，离麦克风越近当作越响 */
    val shownNear: Float get() = 1 / (1 + edge.value * edge.value * 60) * dock.value.coerceIn(0f, 1f)
}

/** 画面在演什么 */
internal enum class CalibrationAct { SHOW, LOOP, NUDGE, BACK, STAY, AGAIN, FOUND, LISTEN, REVEAL }

internal fun actOf(phase: CalibrationPhase, progress: CalibrationProgress): CalibrationAct = when {
    phase == CalibrationPhase.READY -> CalibrationAct.SHOW
    phase == CalibrationPhase.DONE -> CalibrationAct.REVEAL
    progress.round != CalibrationRound.TRY -> CalibrationAct.LISTEN
    else -> when (progress.hint) {
        CalibrationHint.LOOP -> CalibrationAct.LOOP
        CalibrationHint.BACK -> CalibrationAct.BACK
        CalibrationHint.HOLD -> CalibrationAct.STAY
        CalibrationHint.CLOSER -> CalibrationAct.NUDGE
        CalibrationHint.WRONG_SIDE -> CalibrationAct.AGAIN
        CalibrationHint.FOUND -> CalibrationAct.FOUND
        CalibrationHint.TRYING, CalibrationHint.NOT_HEARD, CalibrationHint.ONE_CHANNEL -> CalibrationAct.LISTEN
    }
}

/** 正式在量了，屏幕上才一行一行地画；找麦克风和试音时还没有东西可画 */
internal fun isDrawing(phase: CalibrationPhase, progress: CalibrationProgress): Boolean = phase == CalibrationPhase.MEASURING && progress.round != CalibrationRound.TRY

@Composable
internal fun rememberCalibrationMotion(
    state: HeadphoneCalibrationState, act: CalibrationAct, drawing: Boolean, position: StateFlow<Float>, near: StateFlow<Float>, curves: Int
): CalibrationMotion {
    val motion = remember { CalibrationMotion().apply { if (state.phase == CalibrationPhase.DONE) step.floatValue = 1f } }
    val running by rememberUpdatedState(drawing)
    LaunchedEffect(state.phase, position, near) {
        var last = 0L
        // 结果出来以后画面是静止的，不用再逐帧画
        while (state.phase != CalibrationPhase.DONE) withInfiniteAnimationFrameNanos { now ->
            val elapsed = if (last == 0L) 0.0 else (now - last) / NANOS_PER_SECOND
            last = now
            motion.advance(elapsed, position.value, running)
            motion.approach(elapsed, if (state.phase == CalibrationPhase.MEASURING) near.value else motion.shownNear)
        }
    }
    val comparing by rememberUpdatedState(state.comparing)
    LaunchedEffect(act) {
        when (act) {
            CalibrationAct.SHOW -> motion.show()
            CalibrationAct.LOOP -> motion.loop()
            CalibrationAct.NUDGE -> motion.nudge()
            CalibrationAct.BACK -> motion.comeBack()
            CalibrationAct.STAY -> motion.stay()
            CalibrationAct.AGAIN -> motion.touchAgain()
            CalibrationAct.FOUND -> motion.find()
            CalibrationAct.LISTEN -> motion.listen()
            CalibrationAct.REVEAL -> motion.reveal { comparing }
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
private const val DOCKED_MS = 1_800L

/** 演示时从一头滑到另一头要多久，真的绕也差不多这么慢 */
private const val SLIDE_MS = 3_000
private const val FAR = 0.94f
private const val NUDGE = 0.16f

/** 一遍一遍地演示。每遍之间让出一帧，界面测试就知道它不会停，不用等 */
private suspend inline fun forever(round: () -> Unit) {
    while (true) {
        round()
        withInfiniteAnimationFrameNanos { }
    }
}

/** 系统里关掉了动画 */
private suspend fun still(): Boolean = coroutineContext[MotionDurationScale]?.scaleFactor == 0f

private suspend fun CalibrationMotion.quieten() = coroutineScope {
    launch { open.animateTo(0f, NeriMotion.smooth()) }
    launch { sounding.animateTo(0f, tween(200)) }
    launch { found.animateTo(0f, tween(160)) }
    launch { rows.animateTo(0f, tween(200)) }
    launch { ring.animateTo(1f, tween(260)) }
    step.floatValue = 0f
}

/** 贴住麦克风，略微过头再回来，像磁铁 */
private suspend fun CalibrationMotion.snapOn() = coroutineScope {
    launch { edge.animateTo(0f, NeriMotion.spring(dampingRatio = 0.9f, stiffness = 120f)) }
    launch { sliding.animateTo(0f, NeriMotion.spring(dampingRatio = 0.8f, stiffness = 150f)) }
    dock.animateTo(1f, NeriMotion.spring(dampingRatio = 0.66f, stiffness = 150f))
}

/** 一遍遍演示：左耳机贴着手机边缘滑过去，再回到麦克风 */
private suspend fun CalibrationMotion.show() = coroutineScope {
    launch { quieten() }
    if (still()) return@coroutineScope snapOn()
    forever {
        snapOn()
        delay(DOCKED_MS)
        slideAround()
    }
}

/** 先滑到一头，再慢慢滑到另一头 */
private suspend fun CalibrationMotion.slideAround() = coroutineScope {
    launch { dock.animateTo(1f, NeriMotion.smooth()) }
    launch { sliding.animateTo(1f, NeriMotion.smooth()) }
    edge.animateTo(-FAR, tween(SLIDE_MS / 3, easing = NeriMotion.SmoothInOut))
    edge.animateTo(FAR, tween(SLIDE_MS, easing = NeriMotion.SmoothInOut))
}

private suspend fun CalibrationMotion.loop() = coroutineScope {
    launch { quieten() }
    if (still()) return@coroutineScope snapOn()
    forever {
        slideAround()
        edge.animateTo(-FAR, tween(SLIDE_MS, easing = NeriMotion.SmoothInOut))
    }
}

/** 从两边各滑回麦克风 */
private suspend fun CalibrationMotion.comeBack() = coroutineScope {
    launch { quieten() }
    if (still()) return@coroutineScope snapOn()
    launch { dock.animateTo(1f, NeriMotion.smooth()) }
    launch { sliding.animateTo(1f, NeriMotion.smooth()) }
    var away = if (edge.value < 0) -0.5f else 0.5f
    forever {
        edge.animateTo(0f, NeriMotion.spring(dampingRatio = 0.8f, stiffness = 60f))
        delay(500)
        edge.animateTo(away, tween(700, easing = NeriMotion.SmoothInOut))
        away = -away
    }
}

/** 往左、往右各挪一点，再凑近 */
private suspend fun CalibrationMotion.nudge() = coroutineScope {
    launch { quieten() }
    if (still()) return@coroutineScope snapOn()
    launch { sliding.animateTo(1f, NeriMotion.smooth()) }
    forever {
        dock.animateTo(0.8f, NeriMotion.smooth())
        for (aside in listOf(-NUDGE, NUDGE, 0f)) edge.animateTo(aside, tween(520, easing = NeriMotion.SmoothInOut))
        dock.animateTo(1f, NeriMotion.spring(dampingRatio = 0.66f, stiffness = 150f))
        delay(700)
    }
}

private suspend fun CalibrationMotion.stay() = coroutineScope {
    launch { quieten() }
    snapOn()
}

/** 拿开一点，再贴回去 */
private suspend fun CalibrationMotion.touchAgain() = coroutineScope {
    launch { quieten() }
    snapOn()
    if (still()) return@coroutineScope
    forever {
        dock.animateTo(0.3f, NeriMotion.spring(dampingRatio = 0.9f, stiffness = 90f))
        delay(250)
        dock.animateTo(1f, NeriMotion.spring(dampingRatio = 0.66f, stiffness = 150f))
        delay(900)
    }
}

private suspend fun CalibrationMotion.find() = coroutineScope {
    launch { quieten() }
    launch { snapOn() }
    delay(160)
    found.animateTo(1f, NeriMotion.spring(dampingRatio = 0.62f, stiffness = 260f))
}

private suspend fun CalibrationMotion.listen() = coroutineScope {
    launch { open.animateTo(0f, NeriMotion.smooth()) }
    launch { ring.animateTo(0f, tween(260)) }
    fix.snapTo(0f)
    rows.snapTo(1f)
    step.floatValue = 0f
    snapOn()
    sounding.animateTo(1f, tween(300, easing = LinearEasing))
}

/** 耳机落下去，手机长成卡片；看清原来有多不平，再把它压平。用户这时已经选了“校准前”的，就停在原来的样子 */
private suspend fun CalibrationMotion.reveal(comparing: () -> Boolean) = coroutineScope {
    launch { sounding.animateTo(0f, tween(220)) }
    launch { ring.animateTo(0f, tween(160)) }
    launch { sliding.animateTo(0f, tween(220)) }
    launch { dock.animateTo(0f, tween(420, easing = NeriMotion.EmphasizedAccelerate)) }
    open.animateTo(1f, NeriMotion.spring(dampingRatio = 0.82f, stiffness = 170f))
    fix.flatten { if (comparing()) 0f else 1f }
}

/** 停一下，看清原来的样子，再压平 */
internal suspend fun Animatable<Float, AnimationVector1D>.flatten(target: () -> Float = { 1f }) {
    delay(HOLD_MS)
    animateTo(target(), NeriMotion.spring(dampingRatio = 0.74f, stiffness = 90f))
}

private const val HOLD_MS = 420L
