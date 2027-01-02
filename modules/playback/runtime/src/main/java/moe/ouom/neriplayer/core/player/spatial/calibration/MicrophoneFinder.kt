package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.max
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 耳机的出声口贴着手机边缘绕，听它走到哪里最响
 *
 * 只经过一次不算数：滑得快时，录到的比贴准时小。要离开以后再回来停住，和以前某一次一样响、音色也一样，才算找到
 */
internal class MicrophoneTrail {
    /** 以前每次经过最响的那一刻 */
    private val visits = mutableListOf<Nearness>()

    /** 这一次经过最响的那一刻；刚离开时为空 */
    private var visit: Nearness? = null
    private val held = ArrayDeque<Nearness>()
    private var lowest = Double.MAX_VALUE
    private var latest = 0.0

    /** 已经连着几次听起来是离开了 */
    private var away = 0

    /** 离最响的地方有多近，正在那里是 1 */
    val near: Float
        get() {
            val most = loudest ?: return 0f
            return (1 - (most - latest) / max(most - lowest, USUAL_RANGE)).toFloat().coerceIn(0f, 1f)
        }

    /** 最响的时候也没比周围大多少：要么还没贴上来，要么放得太轻 */
    val faint: Boolean get() = loudest.let { it == null || it - lowest < CLEAR }

    /** 经过了最响的地方，又离开了 */
    val passed: Boolean get() = visits.isNotEmpty()

    /**
     * 还没听到过耳机的声音时为空
     *
     * 有一次特别响，后来两次一样响、却都够不着它：那次是碰巧按得特别紧，不能一直拿它当标准
     */
    private val loudest: Double?
        get() {
            val before = visits.map { it.level }.sortedDescending()
            val lucky = before.size >= 3 && before[0] - before[1] > CLOSE && before[1] - before[2] <= NEARLY
            return listOfNotNull(before.getOrNull(if (lucky) 1 else 0), visit?.level).maxOrNull()
        }

    fun clear() {
        visits.clear()
        visit = null
        held.clear()
        away = 0
        lowest = Double.MAX_VALUE
        latest = 0.0
    }

    /** 声音停下来重新放。不是耳机拿开了，这一次不算数 */
    fun restart() {
        visit = null
        held.clear()
    }

    fun describe(): String = "${visits.joinToString("/") { "%.0f".format(it.level) }} then ${"%.0f".format(latest)} over ${"%.0f".format(lowest)}"

    /** 听到了 [now]，接下来该怎么做 */
    fun add(now: Nearness): CalibrationHint {
        latest = now.level
        lowest = minOf(lowest, now.level)
        val most = loudest ?: now.level
        when {
            // 比这一次最响时小这么多才算离开，停在界线上来回跳的不会被当成经过了好几次。吵的地方离开以后就听不清了，也算
            now.level < (visit?.level ?: most) - AWAY -> leave()
            !now.heard -> held.clear()
            else -> stay(now, most)
        }
        return hint()
    }

    /** 一瞬间变小不算，连着几次都小才是真的离开了 */
    private fun leave() {
        held.clear()
        if (++away < LEFT) return
        visit?.let(visits::add)
        visit = null
    }

    private fun stay(now: Nearness, most: Double) {
        away = 0
        if (visit.let { it == null || now.level > it.level }) visit = now
        // 正好在界线上时，提示不能来回跳
        if (now.level < most - if (held.isEmpty()) CLOSE else CLOSE + STEADY) return held.clear()
        held += now
        while (held.size > HOLD || held.maxOf { it.level } - held.minOf { it.level } > STEADY) held.removeFirst()
    }

    private fun hint(): CalibrationHint = when {
        visits.isEmpty() -> CalibrationHint.LOOP
        held.isEmpty() -> CalibrationHint.BACK
        held.size < HOLD -> CalibrationHint.HOLD
        isSure(held.sortedBy { it.level }[HOLD / 2]) -> CalibrationHint.FOUND
        else -> CalibrationHint.AGAIN
    }

    /** 和以前某一次一样。比最响的那次小一些的，要对得上两次：那次多半是碰巧按得特别紧 */
    private fun isSure(now: Nearness): Boolean {
        val most = requireNotNull(loudest)
        return visits.count(now::isSameAs) >= if (now.level < most - NEARLY) 2 else 1
    }

    private companion object {
        /** 比最响时小这么多分贝，就是离开了；一厘米左右 */
        const val AWAY = 12.0

        /** 连着这么多次，约八分之一秒 */
        const val LEFT = 3

        /** 比最响时小不到这么多，才值得停下来 */
        const val CLOSE = 6.0
        const val NEARLY = 4.0

        /** 贴准时少说也比周围大这么多 */
        const val CLEAR = 20.0

        /** 停住约半秒，中间响度不能差这么多分贝 */
        const val HOLD = 12
        const val STEADY = 3.0

        /** 一开始还不知道贴准了有多响，先当作要比现在高这么多 */
        const val USUAL_RANGE = 24.0
    }
}

/** 放着沙沙声找麦克风，[tell] 告诉用户接下来怎么做，[near] 是离得有多近 */
internal class MicrophoneFinder(
    private val deck: CalibrationDeck, private val analysis: CoroutineDispatcher, private val tell: (CalibrationHint) -> Unit, private val near: (Float) -> Unit
) {
    private val trail = MicrophoneTrail()

    /** 每次经过最响时有多响，写进日志 */
    fun describe(): String = trail.describe()

    /** 听没听到耳机的声音 */
    private var heard = false

    /** 听见过以后，一共听了几次，其中几次被周围的声音盖住了 */
    private var listened = 0
    private var covered = 0

    /** 贴上来的是右耳机 */
    private var wrong = false

    /** 找到了返回空 */
    suspend fun run(): CalibrationProblem? {
        var loudness = Loudness.QUIET
        trail.clear()
        heard = false
        wrong = false
        listened = 0
        covered = 0
        near(0f)
        tell(CalibrationHint.LOOP)
        repeat(MOST_PLAYS) {
            if (play(loudness)) return null
            trail.restart()
            val louder = loudness.next()
            // 还能再响一点就先放响一点，盖过周围的声音
            if (covered > listened / 2 && (louder == null || !trail.faint)) return CalibrationProblem.TOO_NOISY
            if (louder == null && !heard) return CalibrationProblem.TOO_QUIET
            if (trail.faint && louder != null) {
                loudness = louder
                trail.clear()
            }
        }
        return if (wrong) CalibrationProblem.WRONG_SIDE else CalibrationProblem.NOT_FOUND
    }

    /** 放到找着了为止；没听到声音，或者一直很轻的，提早结束好换响一档 */
    private suspend fun play(loudness: Loudness): Boolean = coroutineScope {
        val live = LiveRecording(FloatArray(CalibrationSweep.RATE * SECONDS))
        val end = CompletableDeferred<Boolean>()
        val playing = launch { deck.play(FindingScore(), loudness.volume, live) }
        val listening = launch(analysis) { end.complete(listen(live)) }
        end.await().also {
            playing.cancel()
            listening.cancel()
        }
    }

    private suspend fun listen(live: LiveRecording): Boolean {
        live.recorded.first { live.start >= 0 && it >= live.start }
        for (until in live.start + FindingEar.NEEDED..live.samples.size step HOP) {
            live.recorded.first { it >= until }
            val now = FindingEar.hear(live.samples, until)
            heard = heard || now.heard
            if (heard) listened++
            if (heard && !now.heard) covered++
            val waited = until - live.start
            val hint = trail.add(now)
            if (trail.faint && (trail.passed || waited > (if (heard) PATIENT else GIVE_UP))) return false
            // 另一只耳机也许正放在手机旁边，所以绕回来停住时才分左右
            if (hint in Returned) wrong = FindingEar.isRight(live.samples, until)
            near(trail.near)
            tell(if (wrong) CalibrationHint.WRONG_SIDE else if (!heard && waited > SILENT) CalibrationHint.NOT_HEARD else hint)
            if (hint == CalibrationHint.FOUND && !wrong) return true
        }
        return false
    }

    private companion object {
        /** 一秒听二十几次，跟得上手 */
        const val HOP = FindingSound.PERIOD / 2

        /** 放一次最多这么久，够慢慢绕两三圈；没找着就接着再放 */
        const val SECONDS = 30
        const val MOST_PLAYS = 5

        /** 有的耳机醒过来要三四秒；再等一会儿还没声音，才换响一档 */
        const val SILENT = CalibrationSweep.RATE * 4
        const val GIVE_UP = CalibrationSweep.RATE * 6

        /** 听得到但很轻，也许耳机还没拿过来 */
        const val PATIENT = CalibrationSweep.RATE * 12
        val Returned = setOf(CalibrationHint.HOLD, CalibrationHint.AGAIN, CalibrationHint.FOUND)
    }
}
