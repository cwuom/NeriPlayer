package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.mod.broker.isLocalHost
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 系统浏览器里存着的一个 Cookie。[domain] 以点开头时子域名也能用 */
data class WebCookie(val name: String, val value: String, val domain: String, val path: String)

/**
 * 模组音源的登录网页，规则和安卓的 ModWebLoginPage 一样
 *
 * 页面上可以走到别的网站，例如用第三方账号登录，但那些网站的 Cookie 不会交给模组，交出去的只有它声明过要访问的主机的
 */
class ModWebPage internal constructor(
    val title: String, val url: String, private val done: List<String>, private val hosts: List<String>,
    /** 用户允许这个模组访问局域网 */
    val mayUseLocalNetwork: Boolean
) {
    private val start = url.toHttpUrlOrNull()

    /** 能访问任意网址的模组也只拿得到登录页自己那个主机的 Cookie */
    private val rules = hosts.mapNotNull(NetworkRule::parse).filterNot(NetworkRule::matchesEverything)

    /** 没有写要等哪些 Cookie 时，由用户自己点完成 */
    val finishesByItself: Boolean get() = done.isNotEmpty()

    /** 只打开走 https 的网页。明文的登录页在路上能被改掉，密码就到了别人手里 */
    fun mayOpen(address: String): Boolean = address == BLANK || address.toHttpUrlOrNull()?.let { it.isHttps && mayReach(it.host) } == true

    /** 没有局域网权限的模组，也不能借登录网页碰到这台设备和路由器 */
    fun mayReach(host: String): Boolean = mayUseLocalNetwork || host.isEmpty() || !isLocalHost(host)

    /** 有的网站登录完跳回明文地址，这时改开它的 https 版本。不是明文网页时是 null */
    fun secured(address: String): String? =
        address.toHttpUrlOrNull()?.takeUnless(HttpUrl::isHttps)?.newBuilder()?.scheme("https")?.build()?.toString()?.takeIf(::mayOpen)

    /** [visited] 是走过的网页。同名的以先出现的为准，登录页自己的、整个网站都能用的排在前面 */
    fun readable(visited: List<String>, all: List<WebCookie>): Map<String, String> {
        val cookies = LinkedHashMap<String, String>()
        addresses(visited).forEach { address ->
            all.filter { it.appliesTo(address) }.sortedByDescending { it.path.length }.forEach { if (it.name !in cookies) cookies[it.name] = it.value }
        }
        return cookies
    }

    fun isDone(cookies: Map<String, String>): Boolean = done.isNotEmpty() && done.all { !cookies[it].isNullOrEmpty() }

    /** 等的那几个 Cookie。别的常常自己在变，看不出有没有重新登录 */
    fun proof(cookies: Map<String, String>): Map<String, String> = cookies.filterKeys { it in done }

    private fun addresses(visited: List<String>): List<HttpUrl> {
        val declared = hosts.filter { it != NetworkRule.ANY }.map { "https://${it.replaceFirst("*.", "www.")}/" }
        val pages = (listOf(url) + visited).mapNotNull { it.toHttpUrlOrNull() }.filter(::belongs)
        val sites = pages + declared.mapNotNull { it.toHttpUrlOrNull() }.filter(::belongs)
        return (sites.map { it.at("/") } + pages.map { it.at(it.encodedPath) }).distinctBy { it.toString() }
    }

    private fun HttpUrl.at(path: String): HttpUrl = newBuilder().encodedPath(path).query(null).fragment(null).build()

    private fun belongs(address: HttpUrl): Boolean = address.host == start?.host || rules.any { it.matches(address.host, address.port) }

    private fun WebCookie.appliesTo(address: HttpUrl): Boolean {
        val site = domain.removePrefix(".").lowercase()
        val onSite = address.host == site || domain.startsWith('.') && address.host.endsWith(".$site")
        val folder = path.ifEmpty { "/" }
        val asked = address.encodedPath
        return onSite && (asked == folder || asked.startsWith(folder) && (folder.endsWith('/') || asked[folder.length] == '/'))
    }

    internal companion object {
        const val BLANK = "about:blank"

        /** 登录页不在模组声明的主机里，或者在局域网里而模组没有那个权限时是 null，这样的模组登录以后也用不了 */
        fun of(mod: InstalledMod): ModWebPage? {
            val source = mod.contributions.source ?: return null
            val login = source.login?.web ?: return null
            val address = login.url.toHttpUrlOrNull()?.takeIf(HttpUrl::isHttps) ?: return null
            val hosts = mod.allowedHosts()
            if (hosts.none { it.matches(address.host, address.port) }) return null
            return ModWebPage(source.name, login.url, login.done, hosts.map(NetworkRule::pattern), mod.isGranted(ModPermission.LocalNetwork))
                .takeIf { it.mayOpen(login.url) }
        }
    }
}
