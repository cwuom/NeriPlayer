package moe.ouom.neriplayer.mod.crash

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** 真的在等锁了才往下走。没有等就做完了的话返回 true */
internal suspend fun Deferred<*>.endsWithoutWaiting(): Boolean {
    fun isWaiting() = Thread.getAllStackTraces().any { (thread, stack) ->
        thread.state == Thread.State.BLOCKED && stack.any { it.className == ModCrashWatch::class.java.name }
    }
    withTimeout(10_000) { while (!isCompleted && !isWaiting()) delay(5) }
    return isCompleted
}
