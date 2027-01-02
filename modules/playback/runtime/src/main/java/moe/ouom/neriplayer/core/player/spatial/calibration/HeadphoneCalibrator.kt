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

    /** 从第几帧开始放；开始放之前是负数。耳机还要过一会儿才出声 */
    @Volatile
    var start = -1

    /** 正式的第一段录在第几帧；听出耳机晚多少之前是负数 */
    @Volatile
    var begins = -1
        private set

    /** 录到第几帧为止 */
    @Volatile
    var until = samples.size
        private set

    /** 正式的从第 [from] 帧起，一共 [length] 帧 */
    fun expect(from: Int, length: Int) {
        begins = from
        until = minOf(from + length, samples.size)
    }
}

/** 用耳机放，同时用手机的麦克风录 */
internal interface CalibrationDeck {
    /** [block] 期间别的应用不出声，音量归校准管；结束后还原 */
    @Throws(IOException::class)
    suspend fun hold(block: suspend () -> Unit)

    /** 媒体音量开到 [volume] 成，先安静地录一会儿再放 [sound]，录到 [LiveRecording.until] 或取消为止 */
    @Throws(IOException::class)
    suspend fun play(sound: LiveSound, volume: Float, into: LiveRecording)

    /** 正在放的时候把音量开到 [volume] 成 */
    fun turnUp(volume: Float)
}

/** 录音设备用不了 */
internal class NoMicrophoneException(message: String) : IOException(message)

/** 正式放之前的探路音一直没听到 */
private class SoundLostException(val problem: CalibrationProblem) : Exception()

internal sealed interface CalibrationOutcome {
    /** 两项都见 HeadphoneProfile */
    class Measured(val ears: List<Float>, val checked: List<Float>) : CalibrationOutcome
    class Failed(val problem: CalibrationProblem) : CalibrationOutcome
}

/** 正在放的是第几遍：找麦克风和试音、头一遍、不够响调大重来、补录被吵到的、校正好以后复测 */
enum class CalibrationRound { TRY, FIRST, LOUDER, AGAIN, CHECK }

/** 校准走到哪了。[curves] 是已经听完的每一段，比普通立体声高多少分贝；补录的 [extra] 段不多画曲线；[hint] 只在找麦克风和试音时有用 */
data class CalibrationProgress(
    val curves: List<List<Float>> = emptyList(),
    val total: Int = CalibrationStep.entries.size,
    val extra: Int = 0,
    val round: CalibrationRound = CalibrationRound.FIRST,
    val hint: CalibrationHint = CalibrationHint.LOOP
) {
    /** 连最后的复测一共要放几段 */
    val all: Int get() = total + CalibrationStep.check.size + extra
}

/** 一次完整的校准：先找麦克风、试音，再放普通立体声当参照，再放经过空间音频的，最后按量到的校正好再放一遍核对 */
internal class HeadphoneCalibrator(private val deck: CalibrationDeck, private val analysis: CoroutineDispatcher, private val tone: CalibrationTone) {
    private val sweep = CalibrationSweep.sound(LEVEL)
    private val ping = TryOutSound.left(LEVEL)
    private val mutableProgress = MutableStateFlow(CalibrationProgress())
    val progress: StateFlow<CalibrationProgress> = mutableProgress

    private val mutablePosition = MutableStateFlow(0f)

    /** 正放到第几段，小数是这一段放了几成；补录的接着往下数 */
    val position: StateFlow<Float> = mutablePosition

    private val mutableNear = MutableStateFlow(0f)

    /** 找麦克风时，耳机离它有多近；最近是 1 */
    val near: StateFlow<Float> = mutableNear

    private val takes = CalibrationTakes()
    private val finder = MicrophoneFinder(deck, analysis, ::tell) { mutableNear.value = it }
    private val tryOut = CalibrationTryOut(deck, analysis, ::tell)
    private var tried: TryOutResult? = null
    private var effect: CalibrationEffect? = null
    private var played = 0

    /** 最近一次耳机晚了多少毫秒 */
    private var late = 0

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
        } catch (lost: SoundLostException) {
            return CalibrationOutcome.Failed(lost.problem)
        }
        tried?.problem?.let { return CalibrationOutcome.Failed(it) }
        return withContext(analysis) { conclude(HeadphoneReading(takes)) }
    }

    /** 这一次听得怎么样，写进日志给人查 */
    fun describe(): String = "volume $loudness, found ${finder.describe()}, late $late ms, tried ${tryOut.last?.run { "$left $right" }}, apart ${effect?.apart}, ${takes.describe()}"

    private var loudness = Loudness.QUIET

    private fun tell(hint: CalibrationHint) = mutableProgress.update { it.copy(hint = hint) }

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
        val ready = finder.run()?.let { TryOutResult(Loudness.QUIET, Loudness.LOUDEST, it) } ?: tryOut.run()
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
        val live = LiveRecording(FloatArray(PingFinder.SEARCH + CalibrationSweep.RATE * QUIET_SECONDS + steps.size * CalibrationSweep.SLOT))
        val score = CalibrationScore(steps, sound, ping)
        val before = played
        val watching = live.recorded.onEach { mutablePosition.value = before + place(live, it, steps.size) }.launchIn(this)
        // 录音到头以后不会自己结束，算完就不用再看
        launch(analysis) { analyse(score, live, into) }.invokeOnCompletion { watching.cancel() }
        deck.play(score, loudness.volume, live)
        peak = live.samples.peakOf(0, live.recorded.value)
        played += steps.size
        mutablePosition.value = played.toFloat()
    }

    private fun place(live: LiveRecording, recorded: Int, steps: Int): Float =
        if (live.begins < 0) 0f else ((recorded - live.begins).toFloat() / CalibrationSweep.SLOT).coerceIn(0f, steps.toFloat())

    /** 先听出耳机晚多少，再放正式的。录够一段就算一段，界面上跟着多一条曲线 */
    private suspend fun analyse(score: CalibrationScore, live: LiveRecording, into: CalibrationTakes) {
        val steps = score.steps
        val pings = PingFinder(ping)
        val origin = pings.find(live) ?: throw SoundLostException(if (pings.noisy) CalibrationProblem.TOO_NOISY else CalibrationProblem.STOPPED)
        late = (origin - live.start) * 1_000 / CalibrationSweep.RATE
        score.goOn()
        val begins = origin + score.begins.await()
        live.expect(begins, steps.size * CalibrationSweep.SLOT + TAIL)
        val finder = StepFinder(steps, sweep, begins)
        steps.forEachIndexed { index, step ->
            live.recorded.first { it >= minOf(finder.neededFor(index), live.until) }
            into.add(step, finder.hear(live.samples, index))
            if (into === takes) draw()
        }
    }

    /** 补录过的比第一次准，所以每次全部重画 */
    private fun draw() {
        val best = takes.best()
        val plain = best.getValue(CalibrationStep.PLAIN_LEFT)
        val curves = best.values.map { found -> CalibrationCurve.of { decibels(found.power(it)) - decibels(plain.power(it)) } }
        mutableProgress.update { it.copy(curves = curves) }
    }

    private companion object {
        const val LEVEL = 0.2f
        const val MOST_AGAIN = 2

        /** 开头先安静一会儿，中间接着放正式的也要一会儿 */
        const val QUIET_SECONDS = 4

        /** 最后一段放完，尾巴也要录到 */
        const val TAIL = CalibrationSweep.RATE / 4
    }
}
