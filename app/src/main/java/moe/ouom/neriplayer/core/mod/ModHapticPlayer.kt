package moe.ouom.neriplayer.core.mod

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.mod.haptic.HAPTIC_STEP_MILLIS
import moe.ouom.neriplayer.mod.haptic.HapticFeel
import moe.ouom.neriplayer.mod.haptic.HapticPoint
import moe.ouom.neriplayer.mod.haptic.HapticTouch
import moe.ouom.neriplayer.mod.haptic.ModHaptics
import moe.ouom.neriplayer.mod.haptic.ModVibration
import moe.ouom.neriplayer.mod.haptic.steps
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.hapticFeedbackEnabled

/**
 * 让手机按模组写的触感来震
 *
 * 马达能拼接触感时整段交给系统，快慢由马达自己掌握，最细腻。有的手机不能拼，但厂家把单独一下调得很好，
 * 就一下一下地来，每一下先找厂家调过的，没有的才用强弱变化模仿。[known] 说手机有没有调过这一种
 */
internal class ModHapticPlayer(
    private val context: Context, private val scope: CoroutineScope, private val known: (Vibrator, effect: Int) -> Int = ::effectSupport
) {
    private class Beat(val at: Long, val effect: VibrationEffect)

    private val vibrator: Vibrator? by lazy { context.getSystemService(Vibrator::class.java)?.takeIf(Vibrator::hasVibrator) }
    private var playing: Job? = null

    /** 新的一次会接替还没有震完的 */
    @Synchronized
    fun play(vibration: ModVibration): Boolean {
        val vibrator = vibrator?.takeIf { hapticFeedbackEnabled } ?: return false
        playing?.cancel()
        val beats = vibrator.plan(vibration)
        val single = beats.singleOrNull()?.takeIf { it.at == 0L }
        if (single != null) vibrator.send(single.effect) else playing = scope.launch { vibrator.follow(beats) }
        return true
    }

    fun support(): ModHaptics {
        val vibrator = vibrator ?: return ModHaptics(on = false, strength = false, curve = false, tuned = emptySet())
        val tuned = HapticFeel.entries.filter { feel -> HapticTouch(feel).let { vibrator.tuned(it) ?: vibrator.composition(listOf(it)) } != null }
        return ModHaptics(hapticFeedbackEnabled, vibrator.hasAmplitudeControl(), vibrator.drawsCurves(), tuned.toSet())
    }

    private suspend fun Vibrator.follow(beats: List<Beat>) {
        val start = SystemClock.elapsedRealtime()
        for (beat in beats) {
            delay(start + beat.at - SystemClock.elapsedRealtime())
            if (hapticFeedbackEnabled) send(beat.effect)
        }
    }

    /** 算作触摸反馈，用户在系统里关掉了触摸震动时由系统拦下 */
    private fun Vibrator.send(effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            @Suppress("DEPRECATION")
            vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
        }
    }

    private fun Vibrator.plan(vibration: ModVibration): List<Beat> = when (vibration) {
        is ModVibration.Pattern -> listOf(Beat(0L, VibrationEffect.createWaveform(longArrayOf(0L) + vibration.millis, NO_REPEAT)))
        is ModVibration.Curve -> listOf(Beat(0L, envelope(vibration.points) ?: wave(vibration.steps())))
        is ModVibration.Touches -> touches(vibration.touches)
    }

    private fun Vibrator.touches(touches: List<HapticTouch>): List<Beat> {
        // 就一下、又不改轻重时，厂家调过的点击比拼出来的更像这台手机自己的
        val single = touches.singleOrNull()?.takeIf { it.strength == 1f && it.pauseMillis == 0L }?.let { tuned(it) }
        (single ?: composition(touches))?.let { return listOf(Beat(0L, it)) }
        var at = 0L
        return touches.map { touch ->
            at += touch.pauseMillis
            Beat(at, tuned(touch) ?: wave(touch.feel.steps.map { it * touch.strength })).also { at += touch.feel.millis }
        }
    }

    // ---------- 拼接 ----------

    /** 有一种拼不了就整段都不拼，免得一半细腻一半粗糙 */
    @SuppressLint("WrongConstant")
    private fun Vibrator.composition(touches: List<HapticTouch>): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val parts = touches.map { primitives.getValue(it.feel) }
        if (!areAllPrimitivesSupported(*parts.distinct().toIntArray())) return null
        val composition = VibrationEffect.startComposition()
        touches.forEachIndexed { index, touch ->
            val scale = touch.strength * if (touch.feel == HapticFeel.Click) CLICK_SCALE else 1f
            composition.addPrimitive(parts[index], scale, touch.pauseMillis.toInt())
        }
        return composition.compose()
    }

    // ---------- 厂家调过的单独一下 ----------

    /** 系统不让改这几种的轻重，所以要轻一点就换成更轻的那一种 */
    @SuppressLint("WrongConstant")
    private fun Vibrator.tuned(touch: HapticTouch): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val loudness = touch.feel.peak * touch.strength
        val effect = when {
            touch.feel == HapticFeel.Thud -> EFFECT_THUD.takeIf { touch.strength >= THUD_FROM }
            !touch.feel.isTap -> null
            loudness <= TICK_UNTIL -> HapticFeedbackEffect.Tick.predefinedEffect
            loudness <= CLICK_UNTIL -> HapticFeedbackEffect.Click.predefinedEffect
            else -> HapticFeedbackEffect.Heavy.predefinedEffect
        }
        return effect?.takeIf { isTuned(it) }?.let(VibrationEffect::createPredefined)
    }

    /** 手机说不清楚时，常见的几种由系统兜底，不常见的可能一点反应也没有 */
    private fun Vibrator.isTuned(effect: Int): Boolean = when (known(this, effect)) {
        Vibrator.VIBRATION_EFFECT_SUPPORT_YES -> true
        Vibrator.VIBRATION_EFFECT_SUPPORT_UNKNOWN -> effect != EFFECT_THUD
        else -> false
    }

    // ---------- 曲线和模仿 ----------

    private fun Vibrator.drawsCurves(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && areEnvelopeEffectsSupported()

    /** 系统对每一点有多长有要求，凑不进模组写的时长时返回 null，由 [wave] 来模仿 */
    private fun Vibrator.envelope(points: List<HapticPoint>): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA || !areEnvelopeEffectsSupported()) return null
        val whole = endingInSilence(points, envelopeEffectInfo.minControlPointDurationMillis) ?: return null
        val curve = VibrationEffect.BasicEnvelopeBuilder().setInitialSharpness(points.first().sharpness)
        whole.forEach { curve.addControlPoint(it.strength, it.sharpness, it.millis) }
        return curve.build()
    }

    private fun Vibrator.wave(steps: List<Float>): VibrationEffect =
        VibrationEffect.createWaveform(LongArray(steps.size) { HAPTIC_STEP_MILLIS }, levels(steps, hasAmplitudeControl()), NO_REPEAT)

    internal companion object {
        /** 调不了强弱的马达只在比较强的那一段震，一直是 0 的曲线从头到尾都不震 */
        fun levels(steps: List<Float>, adjustable: Boolean): IntArray {
            if (adjustable) return IntArray(steps.size) { (steps[it] * MAX_AMPLITUDE).roundToInt() }
            val from = steps.max() * PLAIN_FROM
            return IntArray(steps.size) { if (steps[it] > 0f && steps[it] >= from) VibrationEffect.DEFAULT_AMPLITUDE else 0 }
        }

        /** 系统要求最后回到静止。这一段从最后一点里匀出来，总共还是模组写的那么久，震了多少才算得准 */
        fun endingInSilence(points: List<HapticPoint>, shortest: Long): List<HapticPoint>? {
            val last = points.last()
            val whole = if (last.strength == 0f) points
            else points.dropLast(1) + last.copy(millis = last.millis - shortest) + HapticPoint(0f, last.sharpness, shortest)
            return whole.takeIf { all -> all.all { it.millis >= shortest } }
        }

        private const val NO_REPEAT = -1
        private const val MAX_AMPLITUDE = 255

        /** 系统里有这一种，只是没有给它起公开的名字 */
        private const val EFFECT_THUD = 3
        private const val THUD_FROM = 0.75f
        private const val TICK_UNTIL = 0.45f
        private const val CLICK_UNTIL = 0.8f
        private const val PLAIN_FROM = 0.35f

        /** 拼接时最强的点击就是 heavy，普通的轻一些 */
        private const val CLICK_SCALE = 0.7f

        @SuppressLint("InlinedApi")
        private val primitives = mapOf(
            HapticFeel.Tick to Composition.PRIMITIVE_TICK, HapticFeel.Soft to Composition.PRIMITIVE_LOW_TICK,
            HapticFeel.Click to Composition.PRIMITIVE_CLICK, HapticFeel.Heavy to Composition.PRIMITIVE_CLICK,
            HapticFeel.Thud to Composition.PRIMITIVE_THUD, HapticFeel.Spin to Composition.PRIMITIVE_SPIN,
            HapticFeel.Rise to Composition.PRIMITIVE_QUICK_RISE, HapticFeel.Swell to Composition.PRIMITIVE_SLOW_RISE,
            HapticFeel.Fall to Composition.PRIMITIVE_QUICK_FALL
        )
    }
}

@SuppressLint("InlinedApi")
private fun effectSupport(vibrator: Vibrator, effect: Int): Int =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) Vibrator.VIBRATION_EFFECT_SUPPORT_UNKNOWN
    else vibrator.areEffectsSupported(effect).firstOrNull() ?: Vibrator.VIBRATION_EFFECT_SUPPORT_UNKNOWN
