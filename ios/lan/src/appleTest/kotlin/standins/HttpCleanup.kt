@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

import okhttp3.OkHttpClient

/* 系统的网络栈自己管连接和线程，这里只要测试收尾时的几个名字存在 */

object ConnectionPool { fun evictAll() = Unit }
object Dispatcher { val executorService = java.util.concurrent.ExecutorService() }

@Suppress("UnusedReceiverParameter") val OkHttpClient.connectionPool: ConnectionPool get() = ConnectionPool
@Suppress("UnusedReceiverParameter") val OkHttpClient.dispatcher: Dispatcher get() = Dispatcher
