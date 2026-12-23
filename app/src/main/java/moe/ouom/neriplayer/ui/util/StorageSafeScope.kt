package moe.ouom.neriplayer.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.plus
import moe.ouom.neriplayer.core.crash.ExceptionHandler

/**
 * 要写设置或数据库的界面操作用这个作用域
 *
 * [rememberCoroutineScope] 里有一个协程失败，Compose 就会停掉整棵界面树；存储写满时写设置必然失败，
 * 不能因此退出应用。这里只提示没有保存，其余异常仍按崩溃处理
 */
@Composable
internal fun rememberStorageSafeScope(): CoroutineScope {
    val scope = rememberCoroutineScope()
    return remember(scope) { scope + SupervisorJob(scope.coroutineContext[Job]) + storageFailureHandler }
}

private val storageFailureHandler = CoroutineExceptionHandler { _, error ->
    val thread = Thread.currentThread()
    if (!ExceptionHandler.containStorageFailure(thread.name, error)) {
        thread.uncaughtExceptionHandler?.uncaughtException(thread, error)
    }
}
