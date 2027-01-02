package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger

internal enum class PrepareEnd {
    /** 能做的都做完了 */
    DONE,

    /** 剩下的歌或者模型没有下载，要等不按流量计费的网络 */
    NEEDS_NETWORK,

    /** 等了很久还是不宜继续，让系统过一阵再来 */
    LATER
}

/** 一首一首做，不同时做两首：同时只占一份音频和一份模型 */
internal class PrepareRunner(
    private val queue: PrepareQueue,
    private val canDownload: () -> Boolean,
    private val hold: () -> PrepareHold?,
    private val prepare: suspend (PrepareTask) -> PrepareOutcome
) {
    suspend fun run(): PrepareEnd {
        if (canDownload()) queue.retryDeferred()
        try {
            while (true) {
                if (!waitUntilAllowed()) return PrepareEnd.LATER
                val task = queue.next() ?: break
                // 做到一半开始发热或省电的马上停下，等能继续时重来
                val outcome = whileAllowed({ hold() == null }) {
                    withTimeoutOrNull(SONG_LIMIT_MS) { prepare(task) } ?: tooSlow()
                } ?: continue
                if (outcome == PrepareOutcome.FAILED && hold() != null) continue
                queue.finish(task, outcome)
            }
        } finally {
            queue.rest()
        }
        return if (queue.progress.value.run { waitingForNetwork + waitingForModel } > 0) PrepareEnd.NEEDS_NETWORK else PrepareEnd.DONE
    }

    private suspend fun waitUntilAllowed(): Boolean {
        repeat(HOLD_CHECKS) {
            val reason = hold() ?: return true
            queue.hold(reason)
            delay(CHECK_MS)
        }
        return false
    }

    private fun tooSlow(): PrepareOutcome {
        NPLogger.w("SongPrepare", "a song took too long and was skipped")
        return PrepareOutcome.FAILED
    }

    internal companion object {
        const val HOLD_CHECKS = 40
        const val SONG_LIMIT_MS = 10 * 60_000L
    }
}
