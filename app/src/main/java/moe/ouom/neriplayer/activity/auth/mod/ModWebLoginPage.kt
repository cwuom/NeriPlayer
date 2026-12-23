package moe.ouom.neriplayer.activity.auth.mod

import moe.ouom.neriplayer.mod.broker.isLocalHost
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModWebLogin
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 模组音源的登录网页
 *
 * 页面上可以走到别的网站，例如用第三方账号登录，但那些网站的 Cookie 不会交给模组，
 * 交出去的只有它声明过要访问的主机的。[attempt] 原样带回结果里，迟到的结果据此认得出来。
 * [lan] 是用户允许这个模组访问局域网
 */
internal class ModWebLoginPage(
    val title: String, val url: String, val done: List<String>, val hosts: List<String>, val attempt: String = "",
    val lan: Boolean = false
) {
    private val start = url.toHttpUrlOrNull()

    /** 能访问任意网址的模组也只拿得到登录页自己那个主机的 Cookie */
    private val rules = hosts.mapNotNull(NetworkRule::parse).filterNot(NetworkRule::matchesEverything)

    /** 只打开走 https 的网页。明文的登录页在路上能被改掉，密码就到了别人手里 */
    fun mayOpen(address: String): Boolean =
        address == BLANK || address.toHttpUrlOrNull()?.let { it.isHttps && mayReach(it.host) } == true

    /**
     * 网页和里面的图片、脚本能不能从 [host] 取。没有局域网权限的模组，也不能借登录网页碰到这台设备和路由器。
     * 只认得出写明的本机和局域网地址；域名最后连到哪里由浏览器决定，靠 https 的证书把关
     */
    fun mayReach(host: String?): Boolean = lan || host.isNullOrEmpty() || !isLocalHost(host)

    /** 有的网站登录完跳回明文地址，这时改开它的 https 版本。不是明文网页时是 null */
    fun secured(address: String): String? =
        address.toHttpUrlOrNull()?.takeUnless(HttpUrl::isHttps)?.newBuilder()?.scheme("https")?.build()?.toString()

    /**
     * 去这些地址各取一次 Cookie，登录页自己的排在最前面
     *
     * 限定在某个路径下的 Cookie 只有拿那个路径去问才给，所以去过的网页还要按原来的路径再问一遍。
     * 它们排在后面，同名时以整个网站都能用的那个为准
     */
    fun cookieAddresses(visited: Collection<String>): List<String> {
        val declared = hosts.filter { it != NetworkRule.ANY }.map { "https://${it.replaceFirst("*.", "www.")}/" }
        val pages = (listOf(url) + visited).mapNotNull { it.toHttpUrlOrNull() }.filter(::belongs)
        val sites = pages + declared.mapNotNull { it.toHttpUrlOrNull() }.filter(::belongs)
        return (sites.map { it.at("/") } + pages.map { it.at(it.encodedPath) }).distinct()
    }

    private fun HttpUrl.at(path: String): String = newBuilder().encodedPath(path).query(null).fragment(null).build().toString()

    /** 没有写要等哪些 Cookie 时，由用户自己点完成 */
    fun isDone(cookies: Map<String, String>): Boolean = done.isNotEmpty() && done.all { !cookies[it].isNullOrEmpty() }

    private fun belongs(address: HttpUrl): Boolean =
        address.host == start?.host || rules.any { it.matches(address.host, address.port) }

    companion object {
        private const val BLANK = "about:blank"

        /** 登录页不在模组声明的主机里，或者在局域网里而模组没有那个权限时是 null，这样的模组登录以后也用不了 */
        fun of(mod: InstalledMod, login: ModWebLogin, attempt: String = ""): ModWebLoginPage? {
            val address = login.url.toHttpUrlOrNull()?.takeIf(HttpUrl::isHttps) ?: return null
            val hosts = mod.allowedHosts()
            if (hosts.none { it.matches(address.host, address.port) }) return null
            return ModWebLoginPage(
                mod.contributions.source?.name.orEmpty(), login.url, login.done, hosts.map(NetworkRule::pattern), attempt,
                mod.isGranted(ModPermission.LocalNetwork)
            ).takeIf { it.mayOpen(login.url) }
        }
    }
}

/** 网页登录的结果，[cookies] 只有模组声明过的主机的 */
internal class ModWebLoginAnswer(val cookies: Map<String, String>, val url: String, val userAgent: String, val attempt: String = "")

/** 同名的以先出现的为准，登录页自己的 Cookie 排在前面 */
internal fun readCookies(headers: List<String>): Map<String, String> {
    val cookies = LinkedHashMap<String, String>()
    headers.flatMap { it.split(';') }.forEach { part ->
        val name = part.substringBefore('=', "").trim()
        if (name.isNotEmpty() && name !in cookies) cookies[name] = part.substringAfter('=').trim()
    }
    return cookies
}
