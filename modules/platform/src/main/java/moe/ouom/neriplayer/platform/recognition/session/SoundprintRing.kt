package moe.ouom.neriplayer.platform.recognition.session

import kotlin.math.exp

/** 没轮到的小点有多亮 */
private const val REST_LIGHT = 0.2f

/** 画面卡住一会儿之后接着走，不一下子跳过去 */
private const val LONGEST_STEP = 0.05f

private const val RISE_SECONDS = 0.07f
private const val FALL_SECONDS = 0.2f

/** 光绕着走时每一格只亮一瞬间，亮得慢了就到不了最亮 */
private const val BRIGHTEN_SECONDS = 0.03f
private const val DIM_SECONDS = 0.14f
private const val SPEED_SECONDS = 0.35f

/** 光走在前面的那一侧收得很短，像一颗彗星 */
private const val CREST_FRONT = 3f

/**
 * 识曲按钮外面那一圈怎么动。安卓和苹果照着同一份数字画，两边看起来才是同一个东西。
 *
 * 一圈就是要录的十五秒，从十二点方向顺时针走：听到哪里，那里就按声音的大小长出一根，
 * 还没录到的是小点。没有声音可画时有一道光绕着走，越急走得越快。
 */
class SoundprintRing {
    private val heights = FloatArray(SOUNDPRINT_BARS)
    private val lights = FloatArray(SOUNDPRINT_BARS) { REST_LIGHT }
    private var crest = 0f
    private var speed = 0f

    /** 按钮和这一圈之间的声浪有多大，0 到 1 */
    var pulse: Float = 0f
        private set

    fun heightAt(bar: Int): Float = heights[bar]

    fun lightAt(bar: Int): Float = lights[bar]

    fun advance(seconds: Float, phase: RecognitionPhase, sound: Soundprint) {
        val step = seconds.coerceIn(0f, LONGEST_STEP)
        speed += (phase.crestSpeed - speed) * settle(step, SPEED_SECONDS)
        crest = (crest + speed * step).mod(SOUNDPRINT_BARS.toFloat())
        val pulseGoal = if (phase == RecognitionPhase.LISTENING) sound.pulse else 0f
        pulse += (pulseGoal - pulse) * settle(step, if (pulseGoal > pulse) RISE_SECONDS else FALL_SECONDS)
        for (bar in 0 until SOUNDPRINT_BARS) {
            val height = heightGoal(bar, phase, sound)
            heights[bar] += (height - heights[bar]) * settle(step, if (height > heights[bar]) RISE_SECONDS else FALL_SECONDS)
            val light = lightGoal(bar, phase, sound)
            lights[bar] += (light - lights[bar]) * settle(step, if (light > lights[bar]) BRIGHTEN_SECONDS else DIM_SECONDS)
        }
    }

    private fun heightGoal(bar: Int, phase: RecognitionPhase, sound: Soundprint): Float = when (phase) {
        RecognitionPhase.IDLE -> 0f
        RecognitionPhase.WAITING -> 0.16f * crestAt(bar, tail = 14f)
        RecognitionPhase.LISTENING -> sound.heightAt(bar) + sound.pulse * freshAt(bar, sound)
        RecognitionPhase.MATCHING -> {
            val passing = crestAt(bar, tail = 16f)
            sound.heightAt(bar) * (0.45f + 0.65f * passing) + 0.14f * passing
        }
    }

    private fun lightGoal(bar: Int, phase: RecognitionPhase, sound: Soundprint): Float = when (phase) {
        RecognitionPhase.IDLE -> REST_LIGHT + 0.45f * crestAt(bar, tail = 20f)
        RecognitionPhase.WAITING -> REST_LIGHT + (1 - REST_LIGHT) * crestAt(bar, tail = 14f)
        RecognitionPhase.LISTENING -> if (bar <= sound.filled) 1f else REST_LIGHT
        RecognitionPhase.MATCHING -> 0.4f + 0.6f * crestAt(bar, tail = 16f)
    }

    /** 光走到 [bar] 时是 1，走过之后慢慢暗下去 */
    private fun crestAt(bar: Int, tail: Float): Float {
        val behind = (crest - bar).mod(SOUNDPRINT_BARS.toFloat())
        val ahead = SOUNDPRINT_BARS - behind
        return maxOf(exp(-behind / tail), 1 - ahead / CREST_FRONT)
    }

    /** 刚录到的几格还跟着声音跳，越早录的越安稳 */
    private fun freshAt(bar: Int, sound: Soundprint): Float =
        if (bar <= sound.filled) 0.45f * exp((bar - sound.filled) / 3f) else 0f

    private companion object {
        /** 每秒走多少格 */
        val RecognitionPhase.crestSpeed: Float
            get() = when (this) {
                RecognitionPhase.IDLE -> 14f
                RecognitionPhase.WAITING -> 70f
                RecognitionPhase.LISTENING -> 14f
                RecognitionPhase.MATCHING -> 64f
            }

        /** 这一步走完离目标的差距缩小多少；和帧率无关，60 帧和 120 帧看起来一样快 */
        fun settle(step: Float, seconds: Float): Float = 1 - exp(-step / seconds)
    }
}
