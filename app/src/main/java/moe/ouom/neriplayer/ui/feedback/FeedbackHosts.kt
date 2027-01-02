package moe.ouom.neriplayer.ui.feedback

import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update

private const val WAITING_LIMIT = 32

/** 一个能显示提示条的界面 */
internal class FeedbackHost(private val lifecycle: Lifecycle) {
    val state: Lifecycle.State get() = lifecycle.currentState
}

/**
 * 等着显示的提示，和能显示它们的界面
 *
 * 从文件管理器打开歌曲会再开一个主界面，旧的留在后面，它的协程照样在跑。
 * 所以只有最前面的界面能取提示，不然有一部分会显示在看不见的那个上
 */
internal class FeedbackHosts {
    private val hosts = mutableListOf<FeedbackHost>()
    private val waiting = ArrayDeque<AppFeedbackMessage>()
    private val changes = MutableStateFlow(0)

    fun add(host: FeedbackHost) = change { hosts += host }

    fun remove(host: FeedbackHost) = change { hosts -= host }

    /** 有界面显示出来或收起来，最前面的可能换了 */
    fun refresh() = change {}

    fun hasFront(): Boolean = synchronized(this) { front() != null }

    /** 没有界面能显示时返回 false。排得太长就丢掉最早的 */
    fun offer(message: AppFeedbackMessage): Boolean = change {
        if (front() == null) return@change false
        if (waiting.size == WAITING_LIMIT) waiting.removeFirst()
        waiting.add(message)
    }

    /** 等到 [host] 在最前面并且有提示，取走一条 */
    suspend fun next(host: FeedbackHost): AppFeedbackMessage = changes.mapNotNull { take(host) }.first()

    private fun take(host: FeedbackHost): AppFeedbackMessage? =
        synchronized(this) { if (front() === host) waiting.removeFirstOrNull() else null }

    /** 换界面的那一小会儿新旧两个都算显示着，能操作的优先，分不出来就选后打开的 */
    private fun front(): FeedbackHost? {
        val shown = hosts.filter { it.state.isAtLeast(Lifecycle.State.STARTED) }
        return shown.lastOrNull { it.state == Lifecycle.State.RESUMED } ?: shown.lastOrNull()
    }

    private inline fun <T> change(block: () -> T): T {
        val result = synchronized(this, block)
        changes.update { it + 1 }
        return result
    }
}
