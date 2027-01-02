package moe.ouom.neriplayer.ui.viewmodel.calibration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningAnswer
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningFocus
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningPair
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningQuestions
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningSound
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile

/** 正在凭耳朵比较的这一组，[heard] 是已经听够了的 */
internal data class TuningState(val number: Int, val all: Int, val playing: TuningSound, val heard: Set<TuningSound>, val focus: TuningFocus) {
    /** 两种都听过才能选 */
    val ready: Boolean get() = TuningSound.FIRST in heard && TuningSound.SECOND in heard
}

/** 微调是怎么结束的；跳过的不算 */
internal enum class TuningEnd { TUNED, SAME, UNSURE, STOPPED }

/** 一组一组地问，问到完，或者放不出声音为止 */
internal class TuningSession(private val port: HeadphoneCalibrationPort, private val profile: HeadphoneProfile, private val show: (TuningState) -> Unit) {
    private val questions = TuningQuestions()
    private val choice = MutableStateFlow(TuningSound.FIRST)
    private var heard = emptySet<TuningSound>()
    private var chosen = CompletableDeferred<TuningAnswer?>()

    /** 一直问完，中途放不出声音时为空 */
    suspend fun run(): TuningQuestions? {
        while (true) {
            val pair = questions.now ?: return questions
            questions.answer(ask(pair) ?: return null)
        }
    }

    private suspend fun ask(pair: TuningPair): TuningAnswer? = coroutineScope {
        val answer = CompletableDeferred<TuningAnswer?>()
        chosen = answer
        heard = emptySet()
        hear(TuningSound.FIRST)
        val playing = launch {
            port.listen(profile, pair, choice)
            answer.complete(null)
        }
        val listening = launch {
            choice.collectLatest {
                delay(ENOUGH_MS)
                heard = heard + it
                show(pair)
            }
        }
        answer.await().also {
            playing.cancel()
            listening.cancel()
        }
    }

    fun hear(sound: TuningSound) {
        val pair = questions.now ?: return
        choice.value = sound
        show(pair)
    }

    private fun show(pair: TuningPair) = show(TuningState(pair.number, pair.all, choice.value, heard, pair.focus))

    fun answer(answer: TuningAnswer) {
        chosen.complete(answer)
    }

    private companion object {
        /** 一划而过的不算听过 */
        const val ENOUGH_MS = 1_200L
    }
}
