package moe.ouom.neriplayer.network.http

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun <T> Call.awaitResponse(transform: (Response) -> T): T {
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                runCatching {
                    response.use(transform)
                }.onSuccess { value ->
                    if (continuation.isActive) {
                        continuation.resume(value)
                    }
                }.onFailure { error ->
                    if (continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                }
            }
        })
    }
}

/**
 * 在当前线程上执行，没人要结果时立刻断开
 *
 * [awaitResponse] 要排 enqueue 的队，每个主机最多放行 5 个请求，几个卡住的就会让后面的都等着；这里不排队
 */
suspend fun <T> Call.executeCancellable(transform: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    continuation.resumeWith(runCatching { execute().use(transform) })
}
