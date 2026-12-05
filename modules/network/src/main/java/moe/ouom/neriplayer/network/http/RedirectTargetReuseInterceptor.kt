package moe.ouom.neriplayer.network.http

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * 记住同一个地址的跳转目标，之后的请求直接发往目标
 *
 * googlevideo 在请求出口和签发直链时的 IP 对不上时会先 302 到另一个节点；播放和下载都按 Range
 * 分块，每块都要重走一次跳转，走代理时每块多付一到两秒。目标请求失败时作废记录并按原地址重发，
 * 最坏情况只多一次请求
 */
class RedirectTargetReuseInterceptor(
    private val shouldReuse: (HttpUrl) -> Boolean,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val nowMs: () -> Long = System::currentTimeMillis
) : Interceptor {
    private class Target(val url: HttpUrl, val learnedAtMs: Long)

    private val targets = object : LinkedHashMap<HttpUrl, Target>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<HttpUrl, Target>?): Boolean =
            size > maxEntries
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // 只有分块请求每块都要重走跳转；整文件请求只跳一次，照旧走原地址
        if (request.header("Range") == null ||
            !shouldReuse(request.url) ||
            request.tag(FreshRedirectRoute::class.java) != null
        ) {
            return chain.proceed(request)
        }
        proceedToKnownTarget(chain, request)?.let { return it }
        val response = chain.proceed(request)
        remember(request.url, response)
        return response
    }

    private fun proceedToKnownTarget(chain: Interceptor.Chain, request: Request): Response? {
        val target = lookup(request.url) ?: return null
        val response = try {
            chain.proceed(request.newBuilder().url(target).build())
        } catch (error: IOException) {
            if (chain.call().isCanceled()) throw error
            forget(request.url, target, error.javaClass.simpleName)
            return null
        }
        if (response.isSuccessful || response.code == HTTP_RANGE_NOT_SATISFIABLE) {
            return response
        }
        response.close()
        forget(request.url, target, "HTTP ${response.code}")
        return null
    }

    private fun remember(original: HttpUrl, response: Response) {
        val finalUrl = response.request.url
        if (response.priorResponse == null || !response.isSuccessful || finalUrl == original) {
            return
        }
        // 直发目标时会带上原请求的全部头，OkHttp 跨主机跳转会剥掉的鉴权头也在内，目标只能是同类地址
        if (!shouldReuse(finalUrl)) return
        val learned = synchronized(targets) {
            targets.put(original, Target(finalUrl, nowMs()))?.url != finalUrl
        }
        // 只记主机名：完整直链带签名和出口 IP
        if (learned) NPLogger.d(TAG, "redirect target learned: ${original.host} -> ${finalUrl.host}")
    }

    private fun lookup(original: HttpUrl): HttpUrl? = synchronized(targets) {
        val entry = targets[original] ?: return null
        if (nowMs() - entry.learnedAtMs !in 0L until maxAgeMs) {
            targets.remove(original)
            return null
        }
        entry.url
    }

    private fun forget(original: HttpUrl, target: HttpUrl, reason: String) {
        synchronized(targets) {
            targets.remove(original)
        }
        NPLogger.d(TAG, "redirect target dropped: ${target.host}, reason=$reason")
    }

    /**
     * 带上这个 tag 的请求按原地址发，也不改动记录
     *
     * 慢连接的对冲请求要靠调度节点重新分配才可能换到快的节点，直发记住的目标只会再撞上同一个慢节点
     */
    object FreshRedirectRoute

    private companion object {
        const val TAG = "NERI-RedirectReuse"
        const val DEFAULT_MAX_ENTRIES = 64
        // 签名直链通常数小时才过期，节点分配变化更快，十分钟后重新学一次
        const val DEFAULT_MAX_AGE_MS = 10L * 60L * 1000L
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
    }
}
