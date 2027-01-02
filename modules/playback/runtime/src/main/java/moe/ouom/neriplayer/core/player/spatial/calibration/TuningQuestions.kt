package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.random.Random
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning

/** 正在听哪一种；[ORIGINAL] 是没经过空间音频的，拿来对照 */
enum class TuningSound { ORIGINAL, FIRST, SECOND }

enum class TuningAnswer { FIRST, SECOND, SAME }

/** 这一组请用户留意什么：低音，尖、扎耳朵的那一段，最细的高音，还是最后和没调过的比 */
enum class TuningFocus { BASS, HARSH, HISS, LAST }

/** 一组两种音色，[number] 是第几组，[all] 是最多有几组 */
data class TuningPair(val first: EarTuning, val second: EarTuning, val number: Int, val all: Int, val focus: TuningFocus)

/**
 * 凭耳朵微调：低音、齿音、更高的高音各调各的，先比差得远的，再比差得近的，最后和没调过的比
 *
 * 随手乱点也会得出一个结果，所以要防着：
 * - 每一组隔一会儿再问一次，次序重新打乱，两次选得不一样就当没听出区别
 * - 每一轮混进一组答案明摆着的，选错就全都不算
 * - 最后和没调过的比，两次都选中调过的才算
 */
class TuningQuestions(private val random: Random = Random.Default) {
    private enum class Stage { FAR, NEAR, LAST }

    /** [plain] 为真的那种，选 [one] 才对 */
    private class Question(val focus: TuningFocus, val one: EarTuning, val other: EarTuning, val plain: Boolean = false)

    private var stage: Stage? = Stage.FAR
    private var number = 1
    private val rest = ArrayDeque<Question>()

    /** 差得远的时候听得出区别的那几段，才接着比差得近的 */
    private val heard = mutableSetOf(TuningFocus.BASS, TuningFocus.HARSH, TuningFocus.HISS)
    private val earlier = mutableMapOf<TuningFocus, EarTuning>()
    private var wavered = false

    /** 到目前为止选出来的 */
    var found = EarTuning()
        private set

    /** 没听准，所以什么都没调 */
    var unsure = false
        private set

    /** 现在这一组，问完了为空 */
    var now: TuningPair? = null
        private set

    init {
        begin()
        ask()
    }

    fun answer(answer: TuningAnswer) {
        val pair = now ?: return
        val question = rest.removeFirst()
        val chosen = when (answer) {
            TuningAnswer.FIRST -> pair.first
            TuningAnswer.SECOND -> pair.second
            TuningAnswer.SAME -> null
        }
        number++
        if (!question.plain) note(question.focus, chosen) else if (chosen != question.one) return giveUp()
        if (rest.isEmpty()) advance()
        ask()
    }

    private fun note(focus: TuningFocus, chosen: EarTuning?) {
        val before = earlier[focus]
        when {
            before == null && chosen != null -> earlier[focus] = chosen
            before != null && chosen == before -> found = if (focus == TuningFocus.LAST) chosen else found.with(focus, chosen.at(focus))
            else -> {
                wavered = wavered || before != null
                heard -= focus
                rest.removeAll { it.focus == focus && !it.plain }
                if (focus == TuningFocus.LAST) found = EarTuning()
            }
        }
    }

    private fun giveUp() {
        rest.clear()
        stage = null
        found = EarTuning()
        unsure = true
        now = null
    }

    private fun advance() {
        stage = when {
            stage == Stage.FAR && heard.isNotEmpty() -> Stage.NEAR
            stage == Stage.NEAR -> Stage.LAST
            else -> null
        }
        if (stage != null) begin() else unsure = wavered && found == EarTuning()
    }

    /** 排好这一轮：每一组问两次，中间隔着别的 */
    private fun begin() {
        earlier.clear()
        wavered = false
        val each = if (stage == Stage.LAST) listOf(Question(TuningFocus.LAST, EarTuning(), found)) else heard.shuffled(random).map(::apart)
        rest += each + each
        rest.add(random.nextInt(1, rest.size), Question(TuningFocus.HARSH, EarTuning(), PIERCING, plain = true))
    }

    private fun apart(focus: TuningFocus): Question {
        val step = if (stage == Stage.FAR) FAR else NEAR
        return Question(focus, found.with(focus, found.at(focus) - step), found.with(focus, found.at(focus) + step))
    }

    private fun ask() {
        now = rest.firstOrNull()?.let { question ->
            val (first, second) = if (random.nextBoolean()) question.other to question.one else question.one to question.other
            TuningPair(first, second, number, number - 1 + rest.size + later(), question.focus)
        }
    }

    /** 这一轮以后最多还有几组 */
    private fun later(): Int = when {
        stage == Stage.NEAR -> ONE_TWICE
        stage == Stage.FAR && heard.isNotEmpty() -> heard.size * 2 + 1 + ONE_TWICE
        else -> 0
    }

    private fun EarTuning.at(focus: TuningFocus): Float = when (focus) {
        TuningFocus.BASS -> bass
        TuningFocus.HARSH -> presence
        else -> treble
    }

    private fun EarTuning.with(focus: TuningFocus, value: Float): EarTuning = when (focus) {
        TuningFocus.BASS -> copy(bass = value)
        TuningFocus.HARSH -> copy(presence = value)
        else -> copy(treble = value)
    }

    private companion object {
        /** 先差四分贝，谁都听得出来；再差两分贝 */
        const val FAR = 2f
        const val NEAR = 1f

        /** 只有一段要比时：问两次，再加一组明摆着的 */
        const val ONE_TWICE = 3

        /** 又薄又尖，没有人会说它更不刺耳 */
        val PIERCING = EarTuning(presence = 6f, treble = 6f, bass = -6f)
    }
}

/** 连同微调一起交给核心库：接在量出来的那些数后面，没微调过的还是原来那一份 */
internal fun List<Float>.tunedBy(tuning: EarTuning): List<Float> = if (tuning == EarTuning()) this else this + tuning.presence + tuning.treble + tuning.bass
