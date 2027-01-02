package moe.ouom.neriplayer.ui.feedback

import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel

private const val WAITING_LIMIT = 32

private fun waitingMessages() = Channel<AppFeedbackMessage>(WAITING_LIMIT, BufferOverflow.DROP_OLDEST)

/** 一个能显示提示条的界面，[waiting] 是已经交给它的提示 */
internal class FeedbackHost(private val lifecycle: Lifecycle) {
    val waiting = waitingMessages()
    val state: Lifecycle.State get() = lifecycle.currentState
}

/**
 * 每条提示交给哪个界面
 *
 * 从文件管理器打开歌曲会再开一个主界面，旧的留在后面，它的协程照样在跑。
 * 几个界面从同一个队列里取，就有一部分提示显示在看不见的那个上，所以先选好界面，再放进它自己的队列
 */
internal class FeedbackHosts {
    private val hosts = mutableListOf<FeedbackHost>()

    /** 界面关掉时还没轮到的提示，留给下一个打开的界面 */
    private val leftover = waitingMessages()

    @Synchronized
    fun add(host: FeedbackHost) {
        hosts += host
        leftover.moveTo(host.waiting)
    }

    @Synchronized
    fun remove(host: FeedbackHost) {
        hosts -= host
        host.waiting.moveTo(front()?.waiting ?: leftover)
    }

    @Synchronized
    fun hasFront(): Boolean = front() != null

    /** 没有界面能显示时返回 false */
    @Synchronized
    fun offer(message: AppFeedbackMessage): Boolean = front()?.waiting?.trySend(message)?.isSuccess == true

    /** 换界面的那一小会儿新旧两个都算显示着，能操作的优先，分不出来就选后打开的 */
    private fun front(): FeedbackHost? {
        val shown = hosts.filter { it.state.isAtLeast(Lifecycle.State.STARTED) }
        return shown.lastOrNull { it.state == Lifecycle.State.RESUMED } ?: shown.lastOrNull()
    }

    private fun Channel<AppFeedbackMessage>.moveTo(other: Channel<AppFeedbackMessage>) =
        generateSequence { tryReceive().getOrNull() }.forEach { other.trySend(it) }
}
