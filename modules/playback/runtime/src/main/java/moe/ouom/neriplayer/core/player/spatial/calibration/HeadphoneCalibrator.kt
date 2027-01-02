package moe.ouom.neriplayer.core.player.spatial.calibration

import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 边录边看的一段录音：只往后加，[recorded] 以前的不会再变 */
internal class LiveRecording(val samples: FloatArray) {
    val recorded = MutableStateFlow(0)

    /** 第一段大概从第几帧开始放；开始放之前是负数 */
    @Volatile
    var start = -1
}

/** 用耳机放，同时用手机的麦克风录 */
internal interface CalibrationDeck {
    /** [block] 期间别的应用不出声，音量归校准管；结束后还原 */
    @Throws(IOException::class)
    suspend fun hold(block: suspend () -> Unit)

    /** 媒体音量开到 [volume] 成，依次放 [steps]，录满 [into] 才返回；[sweep] 是每一段放的声音 */
    @Throws(IOException::class)
    suspend fun play(steps: List<CalibrationStep>, sweep: FloatArray, volume: Float, into: LiveRecording)

    /** 先安静地录一会儿，再一轮一轮地放：[left] 只给左耳机，隔半轮 [right] 只给右耳机；录满或取消为止 */
    @Throws(IOException::class)
    suspend fun tryOut(left: FloatArray, right: FloatArray, volume: Float, into: LiveRecording)
}

/** 录音设备用不了 */
internal class NoMicrophoneException(message: String) : IOException(message)

internal sealed interface CalibrationOutcome {
    /** 两项都见 HeadphoneProfile */
    class Measured(val ears: List<Float>, val checked: List<Float>) : CalibrationOutcome
    class Failed(val problem: CalibrationProblem) : CalibrationOutcome
}

/** 正在放的是第几遍：试音、头一遍、不够响调大重来、补录被吵到的、校正好以后复测 */
enum class CalibrationRound { TRY, FIRST, LOUDER, AGAIN, CHECK }

/** 校准走到哪了。[curves] 是已经听完的每一段，比普通立体声高多少分贝；补录的 [extra] 段不多画曲线；[hint] 只在试音时有用 */
data class CalibrationProgress(
    val curves: List<List<Float>> = emptyList(),
    val total: Int = CalibrationStep.entries.size,
    val extra: Int = 0,
    val round: CalibrationRound = CalibrationRound.FIRST,
    val hint: CalibrationHint = CalibrationHint.QUIET_PLEASE
) {
    /** 连最后的复测一共要放几段 */
    val all: Int get() = total + CalibrationStep.check.size + extra
}

/** 一次完整的校准：先试音，再放普通立体声当参照，再放经过空间音频的，最后按量到的校正好再放一遍核对 */
internal class HeadphoneCalibrator(private val deck: CalibrationDeck, private val analysis: CoroutineDispatcher, private val tone: CalibrationTone) {
    private val sweep = CalibrationSweep.sound(LEVEL)
    private val mutableProgress = MutableStateFlow(CalibrationProgress())
    val progress: StateFlow<CalibrationProgress> = mutableProgress

    private val mutablePosition = MutableStateFlow(0f)

    /** 正放到第几段，小数是这一段放了几成；补录的接着往下数 */
    val position: StateFlow<Float> = mutablePosition

    private val takes = CalibrationTakes()
    private val tryOut = CalibrationTryOut(deck, analysis) { hint -> mutableProgress.update { it.copy(hint = hint) } }
    private var tried: TryOutResult? = null
    private var effect: CalibrationEffect? = null
    private var played = 0

    /** 最近一次录到的最大值 */
    private var peak = 0f

    suspend fun run(): CalibrationOutcome {
        startOver(CalibrationRound.TRY)
        tried = null
        try {
            deck.hold(::measure)
        } catch (_: NoMicrophoneException) {
            return CalibrationOutcome.Failed(CalibrationProblem.NO_MICROPHONE)
        } catch (_: IOException) {
            return CalibrationOutcome.Failed(CalibrationProblem.INTERRUPTED)
        }
        tried?.problem?.let { return CalibrationOutcome.Failed(it) }
        return withContext(analysis) { conclude(HeadphoneReading(takes)) }
    }

    /** 这一次听得怎么样，写进日志给人查 */
    fun describe(): String = "volume $loudness, tried ${tryOut.last?.run { "$left $right" }}, apart ${effect?.apart}, ${takes.describe()}"

    private var loudness = Loudness.QUIET

    private fun startOver(round: CalibrationRound) {
        takes.clear()
        effect = null
        played = 0
        mutableProgress.value = CalibrationProgress(round = round)
        mutablePosition.value = 0f
    }

    private fun conclude(reading: HeadphoneReading): CalibrationOutcome {
        val problem = reading.problem ?: CalibrationProblem.NO_BETTER.takeIf { effect?.worse == true }
        return problem?.let(CalibrationOutcome::Failed) ?: CalibrationOutcome.Measured(reading.ears(), effect?.after.orEmpty())
    }

    private suspend fun measure() {
        val ready = tryOut.run()
        tried = ready
        if (ready.problem != null) return
        loudness = ready.loudness
        mutableProgress.update { it.copy(round = CalibrationRound.FIRST) }
        listen(CalibrationStep.plain)
        while (!takes.loudEnough && loudness < ready.most && peak < LOUD_FOR_MICROPHONE) {
            loudness = loudness.next() ?: break
            startOver(CalibrationRound.LOUDER)
            listen(CalibrationStep.plain)
        }
        listenAgain(CalibrationStep.plain)
        // 参照都听不清，或者拿错了耳机，后面的不用再放
        if (withContext(analysis) { HeadphoneReading(takes).plainProblem } != null) return
        listen(CalibrationStep.spread)
        listenAgain(CalibrationStep.spread)
        check()
    }

    /** 经过播放时的那一套校正再放一遍，看是不是真的更接近没经过空间音频的样子。没变好时多半是被吵到了，再核对一次 */
    private suspend fun check() {
        val ears = withContext(analysis) { HeadphoneReading(takes).run { if (problem == null) ears() else null } } ?: return
        val sound = withContext(analysis) { tone.corrected(sweep, ears) } ?: return
        mutableProgress.update { it.copy(round = CalibrationRound.CHECK) }
        do {
            if (effect != null) mutableProgress.update { it.copy(extra = it.extra + CalibrationStep.check.size) }
            val last = effect != null
            val heard = CalibrationTakes()
            listen(CalibrationStep.check, sound, heard)
            effect = CalibrationEffect(ears).checkedWith(takes.best().getValue(CalibrationStep.PLAIN_LEFT), heard)
        } while (!last && effect?.worse == true)
    }

    /** 敲桌子、说话只吵到其中几段，补录那几段就行 */
    private suspend fun listenAgain(steps: List<CalibrationStep>) {
        repeat(MOST_AGAIN) {
            val again = withContext(analysis) { takes.toRepeat(steps) }.ifEmpty { return }
            mutableProgress.update { it.copy(extra = it.extra + again.size, round = CalibrationRound.AGAIN) }
            listen(again)
        }
    }

    private suspend fun listen(steps: List<CalibrationStep>, sound: FloatArray = sweep, into: CalibrationTakes = takes) = coroutineScope {
        val live = LiveRecording(FloatArray(CalibrationSweep.RATE * QUIET_SECONDS + steps.size * CalibrationSweep.SLOT))
        val before = played
        val watching = live.recorded.onEach { mutablePosition.value = before + place(live, it, steps.size) }.launchIn(this)
        // 录音到头以后不会自己结束，算完就不用再看
        launch(analysis) { analyse(steps, live, into) }.invokeOnCompletion { watching.cancel() }
        deck.play(steps, sound, loudness.volume, live)
        peak = live.samples.peakOf(0, live.samples.size)
        played += steps.size
    }

    private fun place(live: LiveRecording, recorded: Int, steps: Int): Float =
        if (live.start < 0) 0f else ((recorded - live.start).toFloat() / CalibrationSweep.SLOT).coerceIn(0f, steps.toFloat())

    /** 录够一段就算一段，界面上跟着多一条曲线 */
    private suspend fun analyse(steps: List<CalibrationStep>, live: LiveRecording, into: CalibrationTakes) {
        val finder = StepFinder(steps, sweep)
        steps.forEachIndexed { index, step ->
            live.recorded.first { live.start >= 0 && it >= minOf(finder.neededFor(index, live.start), live.samples.size) }
            val found = finder.hear(live.samples, live.start, index)
            into.add(step, found)
            if (step.ordinal == progress.value.curves.size) draw(found)
        }
    }

    private fun draw(found: HeardStep) {
        val plain = takes.best().getValue(CalibrationStep.PLAIN_LEFT)
        val curve = CalibrationCurve.of { decibels(found.power(it)) - decibels(plain.power(it)) }
        mutableProgress.update { it.copy(curves = it.curves + listOf(curve)) }
    }

    private companion object {
        const val LEVEL = 0.2f
        const val MOST_AGAIN = 2

        /** 开头等放音真正开始，结尾等最后一段的尾巴 */
        const val QUIET_SECONDS = 2
    }
}
