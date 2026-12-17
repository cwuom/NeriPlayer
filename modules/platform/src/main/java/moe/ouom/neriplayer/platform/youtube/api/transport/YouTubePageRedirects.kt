package moe.ouom.neriplayer.platform.youtube.api.transport

import java.io.IOException
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.platform.youtube.api.auth.parseCookieHeader
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val YOUTUBE_PAGE_MAX_REDIRECTS = 5

/** 首页一直在重定向, 拿不到任何内容 */
internal class YouTubePageRedirectException(message: String) : IOException(message)

/**
 * 逐跳跟随 YouTube 首页的重定向
 *
 * 共享客户端没有 CookieJar, 自动跟随会丢掉途中下发的 Cookie, 靠 Cookie 放行的跳转就会一直绕圈;
 * 这里把它们带到下一跳, 仍然绕不出来时尽早失败, 不必空耗 21 次请求
 */
private class YouTubePageRedirects(initial: Request) {
    private val cookies = parseCookieHeader(initial.header("Cookie").orEmpty())
    private var followed = 0

    fun next(request: Request, response: Response): Request? {
        val target = response.takeIf { it.isRedirect }
            ?.header("Location")
            ?.let(request.url::resolve)
            ?: return null
        if (!target.isHttps || ++followed > YOUTUBE_PAGE_MAX_REDIRECTS) {
            throw YouTubePageRedirectException("YouTube page redirect stopped: hops=$followed, target=${target.scheme}://${target.host}")
        }
        if (isYouTubePageHost(request.url.host)) acceptCookies(response)
        return request.newBuilder().url(target).apply {
            // 登录 Cookie 只属于 YouTube, 途经其他站点时不带, 回到 YouTube 再补上
            if (isYouTubePageHost(target.host) && cookies.isNotEmpty()) {
                header("Cookie", cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" })
            } else {
                removeHeader("Cookie")
            }
        }.build()
    }

    private fun acceptCookies(response: Response) {
        response.headers("Set-Cookie").forEach { line ->
            val name = line.substringBefore('=').trim()
            val value = line.substringBefore(';').substringAfter('=', "").trim()
            if (value.isEmpty() || line.contains("Max-Age=0", ignoreCase = true)) cookies.remove(name) else cookies[name] = value
        }
    }
}

private class YouTubePageStep<T>(val next: Request?, val value: T?)

private fun OkHttpClient.withoutRedirects(): OkHttpClient =
    newBuilder().followRedirects(false).followSslRedirects(false).build()

internal fun OkHttpClient.executeYouTubePage(request: Request, read: (Response) -> String): String {
    val client = withoutRedirects()
    val redirects = YouTubePageRedirects(request)
    var current = request
    while (true) {
        client.newCall(current).execute().use { response ->
            current = redirects.next(current, response) ?: return read(response)
        }
    }
}

internal suspend fun OkHttpClient.awaitYouTubePage(request: Request, read: (Response) -> String): String {
    val client = withoutRedirects()
    val redirects = YouTubePageRedirects(request)
    var current = request
    while (true) {
        val step = client.newCall(current).awaitResponse { response ->
            val next = redirects.next(current, response)
            YouTubePageStep(next, if (next == null) read(response) else null)
        }
        current = step.next ?: return step.value.orEmpty()
    }
}
