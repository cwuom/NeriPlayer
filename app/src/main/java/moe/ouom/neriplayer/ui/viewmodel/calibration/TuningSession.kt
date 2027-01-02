package moe.ouom.neriplayer.ui.viewmodel.calibration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningAnswer
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningPair
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningQuestions
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningSound
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile

/** 正在凭耳朵比较的这一组，[heard] 是已经听过的 */
internal data class TuningState(val number: Int, val all: Int, val playing: TuningSound, val heard: Set<TuningSound>) {
    /** 两种都听过才能选 */
    val ready: Boolean get() = TuningSound.FIRST in heard && TuningSound.SECOND in heard
}

/** 微调是怎么结束的；跳过的不算 */
internal enum class TuningEnd { TUNED, SAME, STOPPED }

/** 一组一组地问，问到完，或者放不出声音为止 */
internal class TuningSession(private val port: HeadphoneCalibrationPort, private val profile: HeadphoneProfile, private val show: (TuningState) -> Unit) {
    private val questions = TuningQuestions()
    private val choice = MutableStateFlow(TuningSound.FIRST)
    private var heard = emptySet<TuningSound>()
    private var chosen = CompletableDeferred<TuningAnswer?>()

    /** 选出来的音色，中途放不出声音时为空 */
    suspend fun run(): EarTuning? {
        while (true) {
            val pair = questions.now ?: return questions.found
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
        answer.await().also { playing.cancel() }
    }

    fun hear(sound: TuningSound) {
        val pair = questions.now ?: return
        choice.value = sound
        heard = heard + sound
        show(TuningState(pair.number, pair.all, sound, heard))
    }

    fun answer(answer: TuningAnswer) {
        chosen.complete(answer)
    }
}
