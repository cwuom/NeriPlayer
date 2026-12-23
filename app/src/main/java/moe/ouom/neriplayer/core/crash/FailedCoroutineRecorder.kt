package moe.ouom.neriplayer.core.crash

import androidx.compose.runtime.MonotonicFrameClock
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler

private class FailedCoroutine(val exception: Throwable, val ownedByCompose: Boolean)

private val lastFailure = ThreadLocal<FailedCoroutine>()

/**
 * 全局处理器只拿得到异常，看不出失败的是哪种协程；协程库会先通知这里，再在同一个线程上调用全局处理器
 * 由 META-INF/services 登记，所以要有公开的无参构造函数
 */
class FailedCoroutineRecorder :
    AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {
    override fun handleException(context: CoroutineContext, exception: Throwable) {
        lastFailure.set(FailedCoroutine(exception, ownedByCompose = context[MonotonicFrameClock] != null))
    }
}

/**
 * 只停掉了失败的那个协程，其余部分还能照常运行
 *
 * 界面协程不算：它们一失败，Compose 就停掉整棵界面树，留下来的画面再也不会更新
 * 线程自己抛出的异常也不算：主线程的消息循环已经断开，留下来同样是一个卡死的界面
 */
internal fun isIsolatedCoroutineFailure(exception: Throwable): Boolean {
    val failure = lastFailure.get() ?: return false
    lastFailure.remove()
    return failure.exception === exception && !failure.ownedByCompose
}
