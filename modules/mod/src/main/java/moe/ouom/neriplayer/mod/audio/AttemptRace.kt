package moe.ouom.neriplayer.mod.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** [patienceMillis] 内没有回音就换下一个一起问；有人答上来以后，再给排在前面的 [graceMillis] */
internal class AttemptPace(val patienceMillis: Long, val graceMillis: Long, val parallel: Int)

/**
 * 按 [candidates] 的先后提问，靠前的更好，返回最好的答案
 *
 * 前一个失败就马上问下一个；前一个迟迟不回答，下一个也开始问，不会一直干等。
 * 答案定下来以后，其余还在问的全部取消
 */
internal suspend fun <C, T : Any> firstAnswer(candidates: List<C>, pace: AttemptPace, ask: suspend (C) -> T?): T? =
    coroutineScope {
        val race = AttemptRace(candidates.size) { index, answers -> launch { answers.send(index to ask(candidates[index])) } }
        val found = race.first(pace) ?: return@coroutineScope null
        val best = race.better(found, pace.graceMillis)
        coroutineContext.cancelChildren()
        best.second
    }

private class AttemptRace<T : Any>(
    private val size: Int, private val launch: (index: Int, answers: Channel<Pair<Int, T?>>) -> Job
) {
    private val answers = Channel<Pair<Int, T?>>(Channel.UNLIMITED)
    private val running = HashSet<Int>()
    private var next = 0

    private fun startNext() {
        if (next == size) return
        running += next
        launch(next++, answers)
    }

    suspend fun first(pace: AttemptPace): Pair<Int, T>? {
        startNext()
        while (running.isNotEmpty()) {
            val answer = nextAnswer(if (next == size || running.size >= pace.parallel) null else pace.patienceMillis)
            if (answer != null) {
                running -= answer.first
                answer.second?.let { return answer.first to it }
            }
            startNext()
        }
        return null
    }

    /** 用 select 等，超时的那一刻刚好送到的回答不会丢 */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun nextAnswer(patienceMillis: Long?): Pair<Int, T?>? =
        if (patienceMillis == null) answers.receive()
        else select {
            answers.onReceive { it }
            onTimeout(patienceMillis) { null }
        }

    /** [found] 前面还有没回答的，多等一会儿也许能拿到更好的 */
    suspend fun better(found: Pair<Int, T>, graceMillis: Long): Pair<Int, T> {
        var best = found
        withTimeoutOrNull(graceMillis) {
            while (running.any { it < best.first }) {
                val (index, answer) = answers.receive()
                running -= index
                if (answer != null && index < best.first) best = index to answer
            }
        }
        return best
    }
}
