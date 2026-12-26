package moe.ouom.neriplayer.core.update.route

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 用户对 GitHub 代理的选择：默认关闭；[address] 留空时使用内置的公开代理 */
internal data class GitHubProxyPreference(val enabled: Boolean = false, val address: String = "") {
    val proxies: List<GitHubProxy>
        get() = if (enabled) choices(address) else emptyList()

    companion object {
        fun choices(address: String): List<GitHubProxy> =
            GitHubProxy.parse(address)?.let(::listOf) ?: GitHubProxy.builtIn
    }
}

/**
 * A third-party relay that takes the full GitHub URL after its own address. It can read and change
 * whatever it relays, so what comes through it is checked against digests GitHub gave us directly
 * whenever possible, and Android refuses an update that is not signed with the installed app's key.
 */
internal data class GitHubProxy(val prefix: HttpUrl, val servesApi: Boolean = true) {
    val host: String get() = prefix.host

    fun wrap(url: HttpUrl): HttpUrl = "$prefix$url".toHttpUrl()

    companion object {
        /** 2026-12-26 实测：都能下载发布文件并支持续传；ghproxy.net 不转发接口 */
        val builtIn = listOf(
            GitHubProxy("https://gh-proxy.com/".toHttpUrl()),
            GitHubProxy("https://gh-proxy.org/".toHttpUrl()),
            GitHubProxy("https://ghproxy.net/".toHttpUrl(), servesApi = false)
        )

        private val RELAYED_LINK = Regex("(?<=.)/https?://.*")

        /** 接受“域名”“https 地址”或整段“代理 + GitHub 链接”，统一成以斜杠结尾的前缀 */
        fun parse(value: String): GitHubProxy? {
            val text = value.trim().replace(RELAYED_LINK, "/")
            if (text.isEmpty()) return null
            val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
            val plain = url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null
            if (!url.isHttps || !plain || '.' !in url.host || isGitHub(url.host)) return null
            val prefix = if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
            return GitHubProxy(prefix)
        }

        private fun isGitHub(host: String): Boolean = host == "github.com" || host.endsWith(".github.com")
    }
}
