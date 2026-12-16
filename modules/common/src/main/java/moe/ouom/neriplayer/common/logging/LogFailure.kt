package moe.ouom.neriplayer.common.logging

import kotlinx.coroutines.CancellationException

/** 失败会让功能失效时使用，协程取消属于正常流程，不记录 */
inline fun <T> Result<T>.logFailure(tag: String, message: () -> String): Result<T> {
    val error = exceptionOrNull()
    if (error != null && error !is CancellationException) NPLogger.w(tag, message(), error)
    return this
}

/** 失败后还有后备路径时使用，只留一行原因，避免把正常降级刷成告警 */
inline fun <T> Result<T>.logFallback(tag: String, message: () -> String): Result<T> {
    val error = exceptionOrNull()
    if (error != null && error !is CancellationException) {
        NPLogger.fallback(tag, message(), error)
    }
    return this
}
