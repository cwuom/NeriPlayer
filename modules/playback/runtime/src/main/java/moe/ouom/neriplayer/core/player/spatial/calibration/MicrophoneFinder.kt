package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.log10
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 耳机的出声口贴着手机挪，听它够不够清楚、停没停住
 *
 * 参照和空间音频在同一个地方量，相除以后位置就没有了，所以不必分毫不差地对准那个孔：听得够清楚又停住，就算找到。
 * 刚才有一处响得多时先请用户绕回去，一直停在这里不走也算
 */
internal class MicrophoneTrail {
    /** 停住以来每一次有多响 */
    private val held = ArrayDeque<Double>()

    /** 经过的地方最响有多响；一直听不太清时为空 */
    private var best: Double? = null
    private var loudest = Double.NEGATIVE_INFINITY
    private var latest = Double.NEGATIVE_INFINITY

    /** 最近一小会儿，听到的平均有几成是耳机 */
    private var ours = 0.0
    private var told = CalibrationHint.LOOP

    /** 已经连着几次不够清楚 */
    private var missed = 0

    /** 听得到，却一直不够清楚，已经这么多次 */
    private var weak = 0

    /** 调响以后离得远也听得清，要停久一点才算 */
    var patient = false

    /** 正听得清清楚楚 */
    val clear: Boolean get() = held.isNotEmpty()

    /** 离得有多近：又清楚又不比最响时小，是 1 */
    val near: Float
        get() {
            val share = ours.coerceIn(0.01, 0.99)
            return minOf(FULL + log10(share / (1 - share)) / 2, 1 - (loudest - latest) / RANGE).toFloat().coerceIn(0f, 1f)
        }

    fun describe(): String = "%.2f ours, %.0f dB, best %.0f".format(ours, latest, best ?: Double.NaN)

    fun clear() {
        restart()
        best = null
        loudest = Double.NEGATIVE_INFINITY
        latest = Double.NEGATIVE_INFINITY
        ours = 0.0
        told = CalibrationHint.LOOP
        weak = 0
        patient = false
    }

    /** 声音停下来重新放，要重新停住 */
    fun restart() {
        held.clear()
        missed = 0
    }

    /** 听到了 [now]，接下来该怎么做 */
    fun add(now: Nearness): CalibrationHint {
        latest = now.level
        ours += (now.ours - ours) * NEWEST
        if (now.heard) loudest = maxOf(loudest, now.level)
        // 滑过去的那一下，前后两遍响度不一样，听起来就没有停住时清楚
        if (now.ours >= GLIMPSED) best = maxOf(best ?: now.level, now.level)
        // 刚好在界线上时不能一会儿算一会儿不算
        if (ours >= if (clear) STILL_CLEAR else CLEAR) stay(now.level) else miss(now.heard)
        told = hint()
        return told
    }

    private fun stay(level: Double) {
        missed = 0
        weak = 0
        held += level
        while (held.size > LONG_HOLD || held.max() - held.min() > STEADY) held.removeFirst()
    }

    /** 有人说了个字、碰了一下桌子，不算离开 */
    private fun miss(heard: Boolean) {
        if (heard) weak++
        if (++missed >= LEFT) held.clear()
    }

    private fun hint(): CalibrationHint {
        val below = best?.let { it - latest } ?: 0.0
        val passed = passed(below)
        return when {
            found(below, passed) -> CalibrationHint.FOUND
            passed -> CalibrationHint.BACK
            arrived() -> CalibrationHint.HOLD
            weak >= WEAK || told == CalibrationHint.CLOSER -> CalibrationHint.CLOSER
            else -> CalibrationHint.LOOP
        }
    }

    /** 刚才有一处响得多；已经请用户往回走了，要再近一点才算回到 */
    private fun passed(below: Double): Boolean = below > if (told == CalibrationHint.BACK) CLOSE - STEADY / 2 else CLOSE

    private fun found(below: Double, passed: Boolean): Boolean = below < FAR && held.size >= if (passed || patient) LONG_HOLD else HOLD

    /** 停了一小会儿，或者已经请用户别动了 */
    private fun arrived(): Boolean = told in Arrived || held.size >= if (patient) LONG_HOLD / 2 else SETTLED

    private companion object {
        /** 耳机的声音占到这么多，正式量时就够清楚；八成五是杂音的六倍 */
        const val CLEAR = 0.85
        const val STILL_CLEAR = 0.75
        const val GLIMPSED = 0.6
        const val NEWEST = 0.4

        /** 连着这么多次不够清楚，约八分之一秒，才算离开 */
        const val LEFT = 3

        /** 停住约四分之三秒就算找到；这期间响度不能差这么多分贝，从孔上滑过去时差得比这多 */
        const val HOLD = 18
        const val STEADY = 5.0

        /** 停了四分之一秒，就请用户别动 */
        const val SETTLED = 6

        /** 比最响的地方小这么多，先请用户绕回去；还是停着不走，两秒以后也算 */
        const val CLOSE = 8.0
        const val LONG_HOLD = 47

        /** 比最响的地方小这么多，离开好几厘米了，停多久都不算 */
        const val FAR = 16.0

        /** 听得到却不够清楚，一秒半以后提示左右挪一挪 */
        const val WEAK = 35

        /** 比最响时小这么多分贝，圆环就空了；刚好够清楚时圆环差一点满 */
        const val RANGE = 24.0
        const val FULL = 0.6

        /** 已经请用户停下来了，走过了头又回来也一样 */
        val Arrived = setOf(CalibrationHint.HOLD, CalibrationHint.BACK)
    }
}

/** 放着沙沙声找麦克风，[tell] 告诉用户接下来怎么做，[near] 是离得有多近 */
internal class MicrophoneFinder(
    private val deck: CalibrationDeck, private val analysis: CoroutineDispatcher, private val tell: (CalibrationHint) -> Unit, private val near: (Float) -> Unit
) {
    private val trail = MicrophoneTrail()
    private var loudness = Loudness.USUAL

    /** 听没听到耳机的声音 */
    private var heard = false

    /** 听不清的时候，周围最安静有多少分贝 */
    private var quiet = Double.MAX_VALUE

    /** 贴上来的是右耳机 */
    private var wrong = false

    /** 上一次听清楚或者调响以后，又听了几次 */
    private var idle = 0

    /** 最后听得有多清楚，写进日志 */
    fun describe(): String = "at ${loudness.volume} ${trail.describe()}"

    /** 找到了返回空 */
    suspend fun run(): CalibrationProblem? {
        trail.clear()
        loudness = Loudness.USUAL
        heard = false
        wrong = false
        quiet = Double.MAX_VALUE
        idle = 0
        near(0f)
        tell(CalibrationHint.LOOP)
        return if (play() ?: playAgain() == true) null else problem()
    }

    /** 录满了还没有结论，从头录，再找最后一次 */
    private suspend fun playAgain(): Boolean? {
        trail.restart()
        return play()
    }

    private fun problem(): CalibrationProblem = when {
        wrong -> CalibrationProblem.WRONG_SIDE
        quiet in NOISY..<Double.MAX_VALUE -> CalibrationProblem.TOO_NOISY
        !heard -> CalibrationProblem.TOO_QUIET
        else -> CalibrationProblem.NOT_FOUND
    }

    /** 找到了是真，再找下去也没有用是假，录满了还要接着找是空 */
    private suspend fun play(): Boolean? = coroutineScope {
        val live = LiveRecording(FloatArray(CalibrationSweep.RATE * SECONDS))
        val end = CompletableDeferred<Boolean?>()
        val playing = launch { deck.play(FindingScore(), loudness.volume, live) }
        val listening = launch(analysis) { end.complete(listen(live)) }
        end.await().also {
            playing.cancel()
            listening.cancel()
        }
    }

    private suspend fun listen(live: LiveRecording): Boolean? {
        live.recorded.first { live.start >= 0 && it >= live.start }
        for (until in live.start + FindingEar.NEEDED..live.samples.size step HOP) {
            live.recorded.first { it >= until }
            if (hear(live.samples, until)) return true
            if (!keepGoing()) return false
        }
        return null
    }

    /** 听一次，找到了是真 */
    private fun hear(samples: FloatArray, until: Int): Boolean {
        val now = FindingEar.hear(samples, until)
        val before = heard to wrong
        if (now.heard) heard = true
        val hint = trail.add(now)
        if (!trail.clear) quiet = minOf(quiet, now.noise)
        // 另一只耳机也许正放在手机旁边，所以停住时才分左右
        if (hint in Settled) wrong = FindingEar.isRight(samples, until)
        count(changed = before != heard to wrong)
        near(trail.near)
        tell(told(hint))
        return hint == CalibrationHint.FOUND && !wrong
    }

    /** 刚出声、刚换对耳机时，也从头数 */
    private fun count(changed: Boolean) {
        if (changed || trail.clear && !wrong) idle = 0 else idle++
    }

    private fun told(hint: CalibrationHint): CalibrationHint = when {
        wrong -> CalibrationHint.WRONG_SIDE
        !heard && idle > SILENT -> CalibrationHint.NOT_HEARD
        else -> hint
    }

    /** 一直听不清楚才边放边调响，不用停下来；已经最响了，再等一阵才放弃 */
    private fun keepGoing(): Boolean {
        val louder = loudness.next()
        if (louder == null || wrong) return idle < if (heard) GIVE_UP else ASLEEP
        if (idle >= if (heard) PATIENT else ASLEEP) {
            loudness = louder
            trail.patient = true
            deck.turnUp(louder.volume)
            idle = 0
        }
        return true
    }

    private companion object {
        /** 一秒听二十几次，跟得上手 */
        const val HOP = FindingSound.PERIOD / 2
        private const val SECOND = CalibrationSweep.RATE / HOP

        /** 放一次最多这么久 */
        const val SECONDS = 60

        /** 听得到却不够清楚，多半只是还没贴准，先等用户挪；这么久还不行，才调响一档 */
        const val PATIENT = SECOND * 10

        /** 有的耳机醒过来要三四秒；再等一会儿还没声音，才调响一档 */
        const val SILENT = SECOND * 4
        const val ASLEEP = SECOND * 6
        const val GIVE_UP = SECOND * 20

        /** 安静的房间实测是 -44 */
        const val NOISY = -34.0
        val Settled = setOf(CalibrationHint.HOLD, CalibrationHint.FOUND)
    }
}
