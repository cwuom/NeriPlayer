package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import moe.ouom.neriplayer.ui.animation.AMBIENT_ANIMATION_FRAME_INTERVAL_NANOS
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.animation.LocalUnderFullPlayer
import moe.ouom.neriplayer.ui.animation.isNewAmbientFrameSlot

private const val NANOS_PER_SECOND = 1_000_000_000f
private const val RISE_MILLIS = 900
private const val SURGE_MILLIS = 1_100

/** 一个来回要多少秒 */
private const val CYCLE_SECONDS = 3.2f

/** 起步和停下都有惯性，大约这么多秒跟上 */
private const val EASE_SECONDS = 0.6f
private const val RESTING_FLOW = 0.004f

/** 掉帧以后不补走丢掉的路，不然会跳一下 */
private const val MAX_STEP_SECONDS = 0.1f

/** 音柱动到了哪里。只在绘制时读，动的时候页面不重组 */
@Stable
internal class BarsMotion(risen: Boolean = true) {
    /** 走到一个来回的哪里，0..1 */
    var phase by mutableFloatStateOf(0f)
        private set

    /** 律动的强弱，停下来时先变小再停住，不会僵在半空 */
    var flow by mutableFloatStateOf(0f)
        private set
    internal val rise = Animatable(if (risen) 1f else 0f)
    internal val surge = Animatable(0f)
    val resting: Boolean get() = flow == 0f

    fun advance(seconds: Float, flowing: Boolean) {
        val target = if (flowing) 1f else 0f
        val next = flow + (target - flow) * (1f - exp(-seconds / EASE_SECONDS))
        flow = if (!flowing && next < RESTING_FLOW) 0f else next
        phase = (phase + seconds / CYCLE_SECONDS) % 1f
    }

    suspend fun finishSurge() {
        surge.animateTo(1f, tween((SURGE_MILLIS * (1f - surge.value)).toInt(), easing = LinearEasing))
    }

    /** 浪把音柱往满格推，本来就高的推得少，所以推到顶也不会被削平 */
    fun shape(height: Float, bar: Int, bars: Int): Float {
        val risen = height * risenAt(bar, bars, rise.value)
        return risen + (1f - risen) * SURGE_HEIGHT * surgeAt(bar, bars, surge.value)
    }
}

/**
 * [flowing] 时按情绪自己的节奏一直起伏，停下来以后不再要新的帧。
 *
 * 第一次看到时音柱从左到右升起来，之后回到这一页就是原样；[active] 变成真时推过一道浪
 */
@Composable
internal fun rememberBarsMotion(active: Boolean, flowing: Boolean): BarsMotion {
    var risen by rememberSaveable { mutableStateOf(false) }
    val motion = remember { BarsMotion(risen) }
    val seen = isRoamingSeen()
    LaunchedEffect(motion) {
        risen = true
        motion.rise.animateTo(1f, tween(RISE_MILLIS, easing = LinearEasing))
    }
    var wasActive by remember { mutableStateOf(active) }
    LaunchedEffect(motion, active) {
        val starting = active && !wasActive
        wasActive = active
        if (starting) motion.surge.snapTo(0f)
        // 浪还没推完就按了结束，也要让它走完，不然音柱会一直鼓着
        if (starting || motion.surge.value in 0.001f..0.999f) motion.finishSurge()
    }
    LaunchedEffect(motion, flowing, seen) {
        if (!seen || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        var last = 0L
        while (flowing || !motion.resting) withInfiniteAnimationFrameNanos { now ->
            if (isNewAmbientFrameSlot(last, now, AMBIENT_ANIMATION_FRAME_INTERVAL_NANOS)) {
                if (last != 0L) motion.advance(((now - last) / NANOS_PER_SECOND).coerceAtMost(MAX_STEP_SECONDS), flowing)
                last = now
            }
        }
    }
    return motion
}

/** 这一页此刻看得见吗：在别的标签后面、或者被播放页盖住时都不算 */
@Composable
internal fun isRoamingSeen(): Boolean = LocalPageOnScreen.current && LocalUnderFullPlayer.current?.value != true

/** 刚打开时，音柱从左到右一根根升起来。[progress] 走完 0..1 时全部到位 */
internal fun risenAt(bar: Int, bars: Int, progress: Float): Float {
    val start = RISE_STAGGER * bar / bars
    val own = ((progress - start) / (1f - RISE_STAGGER)).coerceIn(0f, 1f)
    return 1f - (1f - own).pow(3)
}

/** 开始漫游时，一道浪从左推到右，这一根被推起多少，0..1。[progress] 在 0 和 1 时都没有浪 */
internal fun surgeAt(bar: Int, bars: Int, progress: Float): Float {
    val own = (progress * (1f + SURGE_TRAVEL) - SURGE_TRAVEL * bar / bars).coerceIn(0f, 1f)
    return max(0f, sin(own * PI.toFloat()))
}

private const val RISE_STAGGER = 0.55f
private const val SURGE_TRAVEL = 1.4f
private const val SURGE_HEIGHT = 0.5f
