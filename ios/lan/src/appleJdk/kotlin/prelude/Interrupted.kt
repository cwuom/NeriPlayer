@file:Suppress("PackageDirectoryMismatch")

package moe.ouom.neriplayer.kmp.jdk

/** 苹果平台的线程不能从外面打断，等着的一方要靠对方放一个结束标记进来 */
class InterruptedException : Exception()

/** 建好以后不能再改起因，记成附带的错误 */
fun Throwable.initCause(cause: Throwable): Throwable = also { addSuppressed(cause) }

/** JVM 上 `forEach(::addHeader)` 用的是 `java.util.Map` 自己的方法 */
inline fun <K, V> Map<K, V>.forEach(action: (K, V) -> Unit) { for ((key, value) in this) action(key, value) }
