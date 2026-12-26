package moe.ouom.neriplayer.core.update.route

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * 同一份 GitHub 内容的一个可用地址。[throughApi] 是接口提供的文件地址，会直接跳到下载服务器，
 * 不经过 github.com；[isLast] 表示后面没有别的线路，可以多等一会儿
 */
internal data class GitHubEndpoint(
    val url: HttpUrl,
    val proxy: GitHubProxy? = null,
    val throughApi: Boolean = false,
    val isLast: Boolean = false
) {
    val isProxied: Boolean get() = proxy != null

    fun request(userAgent: String): Request.Builder {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
        return if (throughApi) builder.header("Accept", "application/octet-stream") else builder
    }
}

/** 逐条尝试能到达 GitHub 的线路。没有开启代理时只会访问 GitHub 自己的地址 */
internal class GitHubAccess(
    private val proxies: suspend () -> List<GitHubProxy> = { emptyList() }
) {
    // 刚走通的线路排到最前，后面的文件不必再把不通的线路等一遍
    @Volatile
    private var workingHost: String? = null

    /** 接口始终先直连：直连拿到的文件摘要可以核对代理给的内容 */
    suspend fun <T> api(url: HttpUrl, request: suspend (GitHubEndpoint) -> T): T {
        val relayed = proxies().filter { it.servesApi }.map { GitHubEndpoint(it.wrap(url), it) }
        return firstWorking(listOf(GitHubEndpoint(url)) + relayed, request)
    }

    suspend fun <T> file(url: String, apiUrl: String?, request: suspend (GitHubEndpoint) -> T): T {
        val page = url.toHttpUrlOrNull() ?: throw AppUpdateException(AppUpdateError.InvalidMetadata, "Invalid file address")
        val direct = listOfNotNull(
            GitHubEndpoint(page),
            apiUrl?.toHttpUrlOrNull()?.let { GitHubEndpoint(it, throughApi = true) }
        )
        val endpoints = proxies().map { GitHubEndpoint(it.wrap(page), it) } + direct
        return firstWorking(endpoints.sortedByDescending { it.url.host == workingHost }) { endpoint ->
            request(endpoint).also { workingHost = endpoint.url.host }
        }
    }

    private suspend fun <T> firstWorking(endpoints: List<GitHubEndpoint>, request: suspend (GitHubEndpoint) -> T): T {
        val failures = mutableListOf<AppUpdateException>()
        endpoints.forEachIndexed { index, endpoint ->
            val error = try {
                return request(endpoint.copy(isLast = index == endpoints.lastIndex))
            } catch (error: AppUpdateException) {
                error
            } catch (error: IOException) {
                AppUpdateException(AppUpdateError.Network, error.message, error)
            }
            // 取消时 OkHttp 也会抛 IOException，不能当成线路不通继续换
            currentCoroutineContext().ensureActive()
            if (error.settles(endpoint)) throw error
            NPLogger.w(TAG, "GitHub 线路不可用: host=${endpoint.url.host}, proxied=${endpoint.isProxied}, reason=${error.error}, ${error.message}")
            failures += error
        }
        throw summarize(failures, usedProxy = endpoints.any { it.isProxied })
    }

    /** 换线路也不会改变的结果：本机写不进文件，或 GitHub 自己给出的答复 */
    private fun AppUpdateException.settles(endpoint: GitHubEndpoint): Boolean = when (error) {
        AppUpdateError.Storage -> true
        AppUpdateError.NoRelease, AppUpdateError.Verification, AppUpdateError.InvalidMetadata -> !endpoint.isProxied
        else -> false
    }

    private fun summarize(failures: List<AppUpdateException>, usedProxy: Boolean): AppUpdateException {
        val first = failures.first()
        if (!usedProxy) return first
        return failures.firstOrNull { it.error == AppUpdateError.NoRelease }
            ?: failures.firstOrNull { it.error == AppUpdateError.Verification }
            ?: AppUpdateException(AppUpdateError.ProxyUnreachable, first.message, first)
    }

    private companion object {
        const val TAG = "AppUpdate"
    }
}
