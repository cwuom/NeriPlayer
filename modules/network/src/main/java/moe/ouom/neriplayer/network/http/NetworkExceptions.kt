package moe.ouom.neriplayer.network.http

import java.net.ConnectException
import java.net.UnknownHostException
import java.util.Collections
import java.util.IdentityHashMap

fun Throwable.isTransientHttp2StreamReset(): Boolean {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val pending = ArrayDeque<Throwable>()
    pending.add(this)
    while (pending.isNotEmpty()) {
        val current = pending.removeFirst()
        if (!visited.add(current)) continue
        if (current.matchesTransientHttp2StreamReset()) return true
        current.cause?.let(pending::add)
        current.suppressed.forEach(pending::add)
    }
    return false
}

/**
 * 一次也没连上，请求没有发出去，换个地址再发不会重复。
 * OkHttp 自动重连过的话，之前那次失败记在 suppressed 里，那次可能已经发出去了。
 */
fun Throwable.isConnectionNeverMade(): Boolean =
    (listOf(this) + suppressed).all { it is UnknownHostException || it is ConnectException }

private fun Throwable.matchesTransientHttp2StreamReset(): Boolean {
    val message = message.orEmpty()
    val isStreamReset = this::class.java.name == "okhttp3.internal.http2.StreamResetException" ||
        message.startsWith("stream was reset:", ignoreCase = true)
    if (!isStreamReset) return false
    return message.contains("CANCEL", ignoreCase = true) ||
        message.contains("REFUSED_STREAM", ignoreCase = true)
}
