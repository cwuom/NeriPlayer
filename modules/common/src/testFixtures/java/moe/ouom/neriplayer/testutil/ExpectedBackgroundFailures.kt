package moe.ouom.neriplayer.testutil

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 测试故意让后台线程抛异常时用它，比如 OkHttp 把拦截器里的非 IO 异常交给回调后，还会在自己的线程里再抛一次
 *
 * 没有接住的后台异常会让构建失败，这里只放过测试安排好的那一个，别的照样算
 */
fun executorExpecting(isExpected: (Throwable) -> Boolean): ExecutorService = Executors.newCachedThreadPool { task ->
    Thread(task).apply {
        isDaemon = true
        setUncaughtExceptionHandler { thread, error -> if (!isExpected(error)) thread.threadGroup.uncaughtException(thread, error) }
    }
}
