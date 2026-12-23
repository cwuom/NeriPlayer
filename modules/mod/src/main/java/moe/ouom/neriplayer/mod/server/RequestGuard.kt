package moe.ouom.neriplayer.mod.server

import java.security.MessageDigest

/** 请求在交给脚本之前就被拒绝了，[message] 会原样回给对方 */
internal class RequestRefused(val status: Int, message: String) : Exception(message)

/**
 * [query] 已经去掉密钥。[cookie] 不为空时要让浏览器记住密钥，网页接下来的请求才不用再带。
 * 脚本要想一阵才回答，这中间换了密钥的话 [recheck] 会拒绝
 */
internal class Admission(val query: String, val cookie: String?, val allowedOrigin: String?, val recheck: () -> Unit = {})

/**
 * 核对每一个请求从哪里来、有没有密钥
 *
 * 浏览器里的任何网页都能往 `127.0.0.1` 发请求，所以只在本机开放也不能省掉这一步。
 * Host 必须是 IP 地址，网站把自己的域名指到这台设备上也进不来
 */
internal class RequestGuard(
    private val port: Int, private val open: Boolean, private val origins: Set<String>, private val key: () -> String
) {
    fun admit(headers: Map<String, String>, query: String): Admission {
        val host = headers["host"].orEmpty()
        if (!ADDRESS.matches(host)) throw RequestRefused(403, "open this address by its IP address")
        val allowedOrigin = checkOrigin(headers, host)
        val (secrets, rest) = query.split('&').filter(String::isNotEmpty).partition { it.substringBefore('=') == KEY }
        val cleaned = rest.joinToString("&")
        if (open) return Admission(cleaned, null, allowedOrigin)
        // 密钥里没有需要转义的字符，不用解码
        val given = secrets.firstOrNull()?.substringAfter('=', "")
        val used = given ?: bearer(headers)?.takeIf(::isKey) ?: cookie(headers)?.takeIf { sameSite(headers) }
        val recheck: () -> Unit = { if (!isKey(used)) refuseKey() }
        recheck()
        val cookie = if (given == null) null else "${cookieName()}=$given; Path=/; Max-Age=$COOKIE_SECONDS; HttpOnly; SameSite=Strict"
        return Admission(cleaned, cookie, allowedOrigin, recheck)
    }

    /** 跨域的预检请求带不了密钥，只看来源在不在名单里 */
    fun preflight(headers: Map<String, String>): String {
        if (!ADDRESS.matches(headers["host"].orEmpty())) throw RequestRefused(403, "open this address by its IP address")
        return headers["origin"]?.takeIf { it in origins } ?: throw RequestRefused(403, "this website is not allowed")
    }

    /** 返回要在回答里写明的外部来源。自己的网页和不是浏览器的程序都是空 */
    private fun checkOrigin(headers: Map<String, String>, host: String): String? {
        val origin = headers["origin"]
        if (origin != null) {
            if (origin == "http://$host") return null
            if (origin in origins) return origin
            throw RequestRefused(403, "this website is not allowed")
        }
        // 图片和脚本标签不带 Origin，但会说明自己是别的网站放的。用户点链接打开不算
        val foreign = !sameSite(headers) && headers["sec-fetch-mode"] != "navigate"
        if (foreign) throw RequestRefused(403, "this website is not allowed")
        return null
    }

    private fun sameSite(headers: Map<String, String>) = headers["sec-fetch-site"].let { it == null || it == "same-origin" || it == "none" }

    private fun isKey(given: String?) = given != null && MessageDigest.isEqual(given.toByteArray(), key().toByteArray())

    private fun refuseKey(): Nothing = throw RequestRefused(401, "this address needs its key, copy the whole address from the page of the mod in NeriPlayer")

    private fun bearer(headers: Map<String, String>): String? =
        headers["authorization"]?.takeIf { it.startsWith(BEARER, ignoreCase = true) }?.substring(BEARER.length)?.trim()

    private fun cookie(headers: Map<String, String>): String? =
        headers["cookie"]?.split(';')?.map(String::trim)?.firstOrNull { it.startsWith("${cookieName()}=") }?.substringAfter('=')

    /** 浏览器的 Cookie 不分端口，名字里带上端口，几个模组才不会互相覆盖 */
    private fun cookieName() = "neri_key_$port"

    companion object {
        const val KEY = "key"
        private const val BEARER = "Bearer "
        private const val COOKIE_SECONDS = 30 * 24 * 60 * 60
        private val ADDRESS = Regex("""(?:localhost|\d{1,3}(?:\.\d{1,3}){3}|\[[\da-fA-F:.]+])(?::\d{1,5})?""", RegexOption.IGNORE_CASE)
    }
}
