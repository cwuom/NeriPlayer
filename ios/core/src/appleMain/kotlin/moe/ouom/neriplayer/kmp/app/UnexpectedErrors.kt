@file:OptIn(ExperimentalNativeApi::class)

package moe.ouom.neriplayer.kmp.app

import kotlin.experimental.ExperimentalNativeApi

/**
 * 后台任务意外失败时只停掉那一个，应用接着用，和安卓一样。不装的话 Kotlin 会让整个应用退出。
 *
 * [report] 会在出错的那个线程上收到错误的种类和位置。错误信息本身可能带着账号和地址，不能进日志，所以不给
 */
fun surviveUnexpectedErrors(report: (String) -> Unit) {
    setUnhandledExceptionHook { error -> report(outline(error)) }
}

private fun outline(error: Throwable): String {
    val kinds = generateSequence(error) { it.cause }.take(4).joinToString(" <- ") { it::class.qualifiedName ?: "?" }
    val frames = error.getStackTrace()
    val own = frames.filter { OWN.any(it::contains) }.map { it.substringAfter("kfun:").substringBefore("{}").substringBefore(" + ") }
    // 发布版可能认不出名字，留着地址也能对回去
    return "$kinds at ${own.ifEmpty { frames.map(String::trim) }.take(6).joinToString(" < ")}"
}

private val OWN = listOf("kfun:moe.ouom", "kfun:okhttp3")
