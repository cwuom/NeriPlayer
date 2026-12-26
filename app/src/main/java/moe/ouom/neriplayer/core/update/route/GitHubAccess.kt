package moe.ouom.neriplayer.core.update.route

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

/**
 * 同一份 GitHub 内容的一个可用地址。[throughApi] 是接口提供的文件地址，会直接跳到下载服务器，
 * 不经过 github.com；[isWorthWaiting] 表示刚走通过，或者后面没有别的线路，可以多等一会儿
 */
internal data class GitHubEndpoint(
    val url: HttpUrl,
    val proxy: GitHubProxy? = null,
    val throughApi: Boolean = false,
    val isWorthWaiting: Boolean = false
) {
    val isProxied: Boolean get() = proxy != null

    fun request(userAgent: String): Request.Builder {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
        return if (throughApi) builder.header("Accept", "application/octet-stream") else builder
    }
}

/** 短时间请求过多时剩余次数不一定是 0：GitHub 会给 Retry-After，或者只在正文里说明 */
internal fun Response.isRateLimited(): Boolean = code == 429 || code == 403 && (
    header("x-ratelimit-remaining") == "0" || header("Retry-After") != null ||
        peekBody(MAX_REASON_BYTES).string().contains("rate limit", ignoreCase = true)
    )

private const val MAX_REASON_BYTES = 4096L

/** 逐条尝试能到达 GitHub 的线路。没有开启代理时只会访问 GitHub 自己的地址 */
internal class GitHubAccess(
    private val proxies: suspend () -> List<GitHubProxy> = { emptyList() }
) {
    // 刚走通的线路排到最前，后面的文件不必再把不通的线路等一遍
    @Volatile
    private var workingHost: String? = null

    /** 接口始终先直连：直连拿到的文件摘要可以核对代理给的内容 */
    suspend fun <T> api(url: HttpUrl, request: suspend (GitHubEndpoint) -> T): T {
        val relayed = proxies().map { GitHubEndpoint(it.wrap(url), it) }.sortedByDescending { it.url.host == workingHost }
        return firstWorking(listOf(GitHubEndpoint(url)) + relayed, trustsMissing = true) { endpoint ->
            // 直连接口通不代表直连也能下文件，只记住走通的代理
            request(endpoint).also { if (endpoint.isProxied) workingHost = endpoint.url.host }
        }
    }

    /** 代理给的内容无从核对时 [allowsProxy] 为假，只从 GitHub 取 */
    suspend fun <T> file(
        url: String,
        apiUrl: String?,
        allowsProxy: Boolean = true,
        request: suspend (GitHubEndpoint) -> T
    ): T {
        val page = url.toHttpUrlOrNull() ?: throw AppUpdateException(AppUpdateError.InvalidMetadata, "Invalid file address")
        val direct = listOfNotNull(
            GitHubEndpoint(page),
            apiUrl?.toHttpUrlOrNull()?.let { GitHubEndpoint(it, throughApi = true) }
        )
        val relayed = if (allowsProxy) proxies().map { GitHubEndpoint(it.wrap(page), it) } else emptyList()
        val endpoints = relayed + direct
        return firstWorking(endpoints.sortedByDescending { it.url.host == workingHost }, trustsMissing = false) { endpoint ->
            request(endpoint).also { workingHost = endpoint.url.host }
        }
    }

    /** [trustsMissing]：代理转来的“没有”是否可信。接口会原样转来 GitHub 的答复，文件则可能只是代理不支持 */
    private suspend fun <T> firstWorking(
        endpoints: List<GitHubEndpoint>,
        trustsMissing: Boolean,
        request: suspend (GitHubEndpoint) -> T
    ): T {
        val failures = mutableListOf<Failure>()
        endpoints.forEachIndexed { index, endpoint ->
            // 请求期间用户可能已经关掉或换掉了代理
            if (endpoint.proxy != null && endpoint.proxy !in proxies()) return@forEachIndexed
            val error = try {
                return request(endpoint.copy(isWorthWaiting = index == endpoints.lastIndex || endpoint.url.host == workingHost))
            } catch (error: AppUpdateException) {
                error
            } catch (error: IOException) {
                AppUpdateException(AppUpdateError.Network, error.message, error)
            }
            // 取消时 OkHttp 也会抛 IOException，不能当成线路不通继续换
            currentCoroutineContext().ensureActive()
            // 本机写不进文件，换线路也没有用
            if (error.error == AppUpdateError.Storage) throw error
            NPLogger.w(TAG, "GitHub 线路不可用: host=${endpoint.url.host}, proxied=${endpoint.isProxied}, reason=${error.error}, ${error.message}")
            if (endpoint.url.host == workingHost) workingHost = null
            failures += Failure(endpoint, error)
        }
        throw summarize(failures, trustsMissing)
    }

    /** 先看 GitHub 自己的答复，再看代理的；都没有答复才是线路不通 */
    private fun summarize(failures: List<Failure>, trustsMissing: Boolean): AppUpdateException {
        val (relayed, direct) = failures.partition { it.endpoint.isProxied }
        direct.mostTelling(GITHUB_ANSWERS)?.let { return it }
        // 系统时间不对时每条线路都会失败，但先失败的可能是别的原因
        val cause = failures.firstOrNull { it.error.isClockProblem() }?.error ?: failures.first().error
        if (relayed.isEmpty()) return cause
        val isMissing = trustsMissing || relayed.all { it.error.error == AppUpdateError.NoRelease }
        val answers = if (isMissing) PROXY_ANSWERS + AppUpdateError.NoRelease else PROXY_ANSWERS
        return relayed.mostTelling(answers) ?: AppUpdateException(AppUpdateError.ProxyUnreachable, cause.message, cause)
    }

    private fun List<Failure>.mostTelling(answers: List<AppUpdateError>): AppUpdateException? =
        answers.firstNotNullOfOrNull { answer -> firstOrNull { it.error.error == answer }?.error }

    private class Failure(val endpoint: GitHubEndpoint, val error: AppUpdateException)

    private companion object {
        const val TAG = "AppUpdate"

        // 从最能说明该怎么办的排起，和线路的先后无关
        val GITHUB_ANSWERS = listOf(
            AppUpdateError.RateLimited, AppUpdateError.NoRelease, AppUpdateError.Verification, AppUpdateError.InvalidMetadata
        )
        val PROXY_ANSWERS = listOf(AppUpdateError.RateLimited, AppUpdateError.Verification)
    }
}
