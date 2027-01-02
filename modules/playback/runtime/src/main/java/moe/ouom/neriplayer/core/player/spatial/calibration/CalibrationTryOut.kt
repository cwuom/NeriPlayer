package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 找麦克风和试音时告诉用户怎么做，照着做就会自动往下走。前五个依次是绕一圈、绕回最响的地方、停住、拿开再贴一次、找到了 */
enum class CalibrationHint { LOOP, CLOSER, BACK, HOLD, FOUND, TRYING, NOT_HEARD, WRONG_SIDE, ONE_CHANNEL }

/**
 * 放多响。耳机离开耳朵以后，有的比别的小得多，不够响就换下一档
 *
 * 到八成为止：声音小的 AirPods 贴准以后六成就量得出来，再响只会吵人，离得远也会被当成找到了
 */
internal enum class Loudness(val volume: Float) {
    QUIET(0.4f), USUAL(0.6f), LOUD(0.8f);

    fun next(): Loudness? = entries.getOrNull(ordinal + 1)
}

/** 试音的一轮：给左耳机的从低滑到高，给右耳机的从高滑到低，反算时不会认错是哪一只 */
internal object TryOutSound {
    const val SLOT = CalibrationSweep.RATE * 3 / 5
    const val LENGTH = CalibrationSweep.RATE / 5
    private const val LOW = 1_000.0
    private const val HIGH = 10_000.0

    fun left(level: Float): FloatArray = CalibrationSweep.slide(LENGTH, LOW, HIGH, level)
    fun right(level: Float): FloatArray = left(level).reversedArray()
}

/** 一轮里听到的。[place] 是左耳机那一声晚了多少，[left]、[right] 是两声各比底噪高多少分贝，[peak] 是录到的最大值 */
internal class TryOutRound(private val place: Int, val left: Double, val right: Double, val peak: Float) {
    private val louder = maxOf(left, right)
    val heard: Boolean get() = louder >= HEARD

    /** 和上一轮对得上，才是耳机放出来的，不是碰巧响了一下 */
    fun follows(before: TryOutRound?): Boolean =
        before != null && heard && before.heard && abs(place - before.place) < STEADY_PLACE && abs(louder - before.louder) < STEADY_LEVEL

    val hint: CalibrationHint
        get() = when {
            !heard -> CalibrationHint.NOT_HEARD
            right > left + SAME -> CalibrationHint.WRONG_SIDE
            right > left - SAME -> CalibrationHint.ONE_CHANNEL
            else -> CalibrationHint.TRYING
        }

    companion object {
        const val HEARD = 9.0
        private const val STEADY_LEVEL = 2.0
        private const val STEADY_PLACE = CalibrationSweep.RATE / 100

        /** 两只耳机放的一样响，就是左右被合成了一路；正常的差十几分贝 */
        const val SAME = 3.0
    }
}

/** 从录音里一轮一轮地听，先听底噪 */
internal class TryOutEars(private val left: FloatArray, private val right: FloatArray) {
    private var quiet = 0.0

    /** 周围太吵，开到最响也听不清耳机 */
    val noisy: Boolean get() = decibels(quiet) > NOISY

    /** 还没放出声音的那一小段，[until] 之前的都算 */
    fun listenToNoise(recorded: FloatArray, until: Int) {
        val from = (until - NOISE_LENGTH - TryOutSound.LENGTH).coerceAtLeast(0)
        val response = CalibrationSweep.response(recorded, from, NOISE_LENGTH + TryOutSound.LENGTH, left)
        quiet = (0 until NOISE_LENGTH).sumOf { response[it] * response[it] } / NOISE_LENGTH * WIDTH
    }

    /** [from] 起的一轮。蓝牙晚多久不知道，先找更响的那一声，另一声一定隔着半轮 */
    fun hear(recorded: FloatArray, from: Int): TryOutRound {
        val up = CalibrationSweep.response(recorded, from, NEEDED, left)
        val down = CalibrationSweep.response(recorded, from, NEEDED, right)
        val first = up.peak(0, TryOutSound.SLOT)
        val second = down.peak(0, TryOutSound.SLOT)
        val place = if (abs(up[first]) >= abs(down[second])) first else (second + TryOutSound.SLOT / 2) % TryOutSound.SLOT
        return TryOutRound(place, clearOf(up, place), clearOf(down, place + TryOutSound.SLOT / 2), recorded.peakOf(from, from + NEEDED))
    }

    /** [from] 起的 [within] 帧里，左耳机那一声最像是在哪、比底噪高多少分贝 */
    fun find(recorded: FloatArray, from: Int, within: Int): Pair<Int, Double> {
        val response = CalibrationSweep.response(recorded, from, within + WIDTH + TryOutSound.LENGTH, left)
        val place = response.peak(0, within)
        return from + place to clearOf(response, place)
    }

    private fun clearOf(response: DoubleArray, place: Int): Double = decibels(response.energyAt(place)) - decibels(quiet)

    private fun DoubleArray.energyAt(place: Int): Double =
        (maxOf(0, place - BEFORE) until minOf(size, place - BEFORE + WIDTH)).sumOf { this[it] * this[it] }

    companion object {
        private const val BEFORE = CalibrationSweep.RATE / 250
        private const val WIDTH = CalibrationSweep.RATE * 3 / 200
        private const val NOISE_LENGTH = CalibrationSweep.RATE / 2

        /** 安静的房间实测是 -61 到 -55，入耳式耳机六成音量时是 -33 */
        private const val NOISY = -40.0

        /** 在一段里找一声，这一段后面还要多录这么多帧 */
        const val AFTER = WIDTH + TryOutSound.LENGTH

        /** 听一轮要录这么多帧 */
        const val NEEDED = TryOutSound.SLOT * 3 / 2 + WIDTH + TryOutSound.LENGTH
    }
}

/** 试音的结果：用哪一档音量，以后最多能调到哪一档，或者为什么量不了 */
internal class TryOutResult(val loudness: Loudness, val most: Loudness, val problem: CalibrationProblem?)

/** 已经录到这么响，再调大一档、两个声道一起放，麦克风就会录破 */
internal const val LOUD_FOR_MICROPHONE = 0.2f

internal fun FloatArray.peakOf(from: Int, until: Int): Float {
    var most = 0f
    for (i in from until minOf(until, size)) most = maxOf(most, abs(this[i]))
    return most
}

/**
 * 正式量之前先试音：听周围有多吵，等耳机真的出声，看左右有没有分开，再定音量
 *
 * 有的耳机刚开始放的三四秒不出声，直接量会少掉开头几段；有的只戴一只时会把左右合成一路，量出来是错的
 */
internal class CalibrationTryOut(private val deck: CalibrationDeck, private val analysis: CoroutineDispatcher, private val tell: (CalibrationHint) -> Unit) {
    private val left = TryOutSound.left(LEVEL)
    private val right = TryOutSound.right(LEVEL)

    /** 最后听到的，写进日志 */
    var last: TryOutRound? = null
        private set
    private var noisy = false

    suspend fun run(): TryOutResult {
        last = null
        var volume = Volume(Loudness.QUIET, Loudness.LOUD)
        repeat(MOST_PLAYS) {
            val found = play(volume.now)
            if (found.settles(volume)) return TryOutResult(volume.now, volume.most, found.hint.problem)
            volume = volume.after(found.hint)
        }
        return TryOutResult(volume.now, volume.most, last?.hint?.problem)
    }

    /** 现在用哪一档，最多能调到哪一档 */
    private data class Volume(val now: Loudness, val most: Loudness) {
        fun after(hint: CalibrationHint): Volume = when (hint) {
            CalibrationHint.TRYING, CalibrationHint.NOT_HEARD -> copy(now = now.next() ?: now)
            // 请用户戴上右耳机以后，就不能再调响了
            CalibrationHint.ONE_CHANNEL -> copy(most = now)
            else -> this
        }
    }

    /** 左右不对的要等用户改好，别的调到最响就有结论了 */
    private fun TryOutRound.settles(volume: Volume): Boolean = when (hint) {
        CalibrationHint.TRYING -> loudEnough || volume.now >= volume.most
        CalibrationHint.NOT_HEARD -> volume.now >= volume.most
        else -> false
    }

    private val TryOutRound.loudEnough: Boolean get() = left >= ENOUGH || peak >= LOUD_FOR_MICROPHONE

    private val CalibrationHint.problem: CalibrationProblem?
        get() = when (this) {
            CalibrationHint.TRYING -> null
            CalibrationHint.WRONG_SIDE -> CalibrationProblem.WRONG_SIDE
            CalibrationHint.ONE_CHANNEL -> CalibrationProblem.ONE_CHANNEL
            else -> if (noisy) CalibrationProblem.TOO_NOISY else CalibrationProblem.TOO_QUIET
        }

    /** 放到听清楚了为止；没听清楚，或者左右不对，就一直放到头，中途改好了随时算数 */
    private suspend fun play(loudness: Loudness): TryOutRound = coroutineScope {
        val live = LiveRecording(FloatArray(CalibrationSweep.RATE * SECONDS))
        val found = CompletableDeferred<TryOutRound>()
        val playing = launch { deck.play(TryOutScore(left, right), loudness.volume, live) }
        val listening = launch(analysis) { listen(live, found) }
        found.await().also {
            playing.cancel()
            listening.cancel()
        }
    }

    private suspend fun listen(live: LiveRecording, found: CompletableDeferred<TryOutRound>) {
        val ears = TryOutEars(left, right)
        live.recorded.first { live.start >= 0 && it >= live.start }
        ears.listenToNoise(live.samples, live.start)
        noisy = ears.noisy
        if (last == null) tell(CalibrationHint.TRYING)
        var before: TryOutRound? = null
        var silent = 0
        var from = live.start
        while (from + TryOutEars.NEEDED <= live.samples.size) {
            live.recorded.first { it >= from + TryOutEars.NEEDED }
            val now = ears.hear(live.samples, from)
            last = now
            if (now.follows(before)) {
                tell(now.hint)
                if (now.hint == CalibrationHint.TRYING) break
            } else if (!now.heard && ++silent == SILENT_ROUNDS) {
                tell(CalibrationHint.NOT_HEARD)
            }
            before = now
            from += TryOutSound.SLOT
        }
        found.complete(requireNotNull(last))
    }

    private companion object {
        const val LEVEL = 0.2f

        /** 放一次最多这么久；刚开始不出声的耳机等它醒 */
        const val SECONDS = 8
        const val MOST_PLAYS = 6

        /** 这么多轮都没听到才提醒，约五秒；有的耳机醒过来要三四秒 */
        const val SILENT_ROUNDS = 6

        /** 高出底噪这么多，正式量的时候每个频率平均就有 40 分贝 */
        const val ENOUGH = 30.0
    }
}
