package moe.ouom.neriplayer.mod.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 同一个问题只查一遍，查询期间来问的人等同一个结果。结果交出去就不再保留，下次重新查
 *
 * 等不及先走的人还会回来：平台自己也放不了时，会接着等刚才没查完的那次。
 * 所以没人等了也再查 [lingerMillis]，还是没人来才取消
 */
internal class SharedWork<T : Any>(private val scope: CoroutineScope, private val lingerMillis: Long) {
    private class Work<T>(val answer: Deferred<T?>) {
        var waiting = 0
        var farewell: Job? = null
    }

    private val running = HashMap<String, Work<T>>()

    /** 超过 [timeoutMillis] 返回 null */
    suspend fun await(key: String, timeoutMillis: Long, start: suspend () -> T?): T? {
        val work = join(key, start)
        var answered = false
        try {
            return withTimeoutOrNull(timeoutMillis) { work.answer.await().also { answered = true } }
        } finally {
            // 自己被取消说明这首歌不播了，不值得再为它占着网络
            leave(key, work, answered, if (currentCoroutineContext().isActive) lingerMillis else SKIPPED_LINGER_MILLIS)
        }
    }

    private fun join(key: String, start: suspend () -> T?): Work<T> = synchronized(running) {
        running.getOrPut(key) { Work(scope.async { start() }) }.also {
            it.waiting++
            it.farewell?.cancel()
        }
    }

    private fun leave(key: String, work: Work<T>, answered: Boolean, linger: Long) = synchronized(running) {
        work.waiting--
        when {
            answered -> running.remove(key, work)
            work.waiting == 0 -> work.farewell = scope.launch {
                delay(linger)
                drop(key, work)
            }
        }
    }

    private fun drop(key: String, work: Work<T>): Unit = synchronized(running) {
        if (work.waiting > 0) return
        running.remove(key, work)
        work.answer.cancel()
    }

    private companion object {
        /** 预先查好下一首和真正开始播放之间会有一瞬间没人等 */
        const val SKIPPED_LINGER_MILLIS = 300L
    }
}
