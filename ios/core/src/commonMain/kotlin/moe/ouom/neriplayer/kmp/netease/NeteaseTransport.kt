package moe.ouom.neriplayer.kmp.netease

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import moe.ouom.neriplayer.kmp.crypto.secureRandomHex
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.cookieHeader
import moe.ouom.neriplayer.kmp.net.encodeQuery
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_CHECK_TOKEN_HEADER
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_WEB_REFERER
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_WEB_USER_AGENT
import moe.ouom.neriplayer.platform.netease.api.request.neteaseWebPlayerCookies

/** 一个账号和它的那次登录。换账号时登录凭据先换、账号信息后换，两样分开拿可能是两个人的，所以记在一起 */
internal class NeteaseLogin(val userId: Long, val session: Any)

/** 网易云的加密请求与登录态。换账号时整份会话一起换掉，旧请求不会带着新账号的 Cookie */
internal class NeteaseTransport(
    private val http: HttpTransport,
    /** 只在测试里换掉，用来看到真正送去加密的内容 */
    private val seal: (json: String) -> Map<String, String> = { NeteaseCipher.weapi(it) }
) {
    private class Session(val persisted: Map<String, String>) {
        val runtime = HashMap<String, String>()
        val context = mapOf(
            "__remember_me" to "true",
            "_ntes_nuid" to secureRandomHex(16),
            "NMTID" to secureRandomHex(16)
        )
        val loggedIn: Boolean get() = !persisted["MUSIC_U"].isNullOrBlank()
    }

    private val lock = Mutex()
    private var session = Session(emptyMap())

    suspend fun setCookies(cookies: Map<String, String>) = lock.withLock {
        if (session.persisted != cookies) session = Session(cookies)
    }

    suspend fun isLoggedIn(): Boolean = lock.withLock { session.loggedIn }

    /** 现在这份登录实际在用的 Cookie，没登录时为空 */
    suspend fun sessionCookies(): Map<String, String>? {
        val active = lock.withLock { session }
        return if (active.loggedIn) cookies(active) else null
    }

    /** 记下现在登录的这一次，交给 [weapi] 就只认它；没登录时是 null。要连着账号一起用时见 [NeteaseLogin] */
    suspend fun pin(): Any? = lock.withLock { session.takeIf { it.loggedIn } }

    /** [pinned] 之后换过账号或退出时直接失败，免得改到另一个账号里 */
    suspend fun weapi(path: String, pinned: Any? = null, params: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        withContext(Dispatchers.Default) {
            val (active, csrf) = webSession(pinned)
            post(
                session = active,
                url = "https://music.163.com/weapi$path?csrf_token=$csrf",
                form = seal(buildJsonObject(params).toString())
            )
        }

    /**
     * 和 [weapi] 一样，但身份换成网页播放器，[checkToken] 另外放进请求头。
     *
     * 收藏歌单只认网页播放器，会话默认带的 os=pc 会被固定拒绝。[params] 返回 null 就不发了，这里也返回 null
     */
    suspend fun asWebPlayer(path: String, pinned: Any, checkToken: String?, params: suspend (csrf: String) -> Map<String, String>?): JsonObject? =
        withContext(Dispatchers.Default) {
            val (active, csrf) = webSession(pinned)
            val body = params(csrf) ?: return@withContext null
            post(
                session = active,
                url = "https://music.163.com/weapi$path?csrf_token=$csrf",
                form = seal(JsonObject(body.mapValues { JsonPrimitive(it.value) }).toString()),
                headers = headers(neteaseWebPlayerCookies(cookies(active)), NETEASE_WEB_USER_AGENT, NETEASE_WEB_REFERER) +
                    listOfNotNull(checkToken?.let { NETEASE_CHECK_TOKEN_HEADER to it })
            )
        }

    /** [pinned] 同 [weapi] */
    suspend fun eapi(path: String, host: String = "interface", pinned: Any? = null, params: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        withContext(Dispatchers.Default) {
            val active = activeSession(pinned)
            post(
                session = active,
                url = "https://$host.music.163.com/eapi$path",
                form = NeteaseCipher.eapi("/eapi$path", buildJsonObject(params).toString())
            )
        }

    suspend fun api(path: String, form: Map<String, String> = emptyMap()): JsonObject =
        withContext(Dispatchers.Default) {
            post(lock.withLock { session }, "https://music.163.com/api$path", form)
        }

    private suspend fun cookies(target: Session): Map<String, String> = lock.withLock {
        buildMap {
            putAll(target.context)
            putAll(target.persisted)
            putAll(target.runtime)
            if (this["os"] == null) put("os", "pc")
            if (this["appver"] == null) put("appver", "8.10.35")
        }
    }

    /** 现在的会话和它的 __csrf。缺 __csrf 时要先去取，取的时候也可能换了账号，所以取完再核对一次 [pinned] */
    private suspend fun webSession(pinned: Any?): Pair<Session, String> {
        val active = activeSession(pinned)
        if (active.loggedIn && cookies(active)["__csrf"] == null) {
            fetchCsrf(active)
            activeSession(pinned)
        }
        return active to cookies(active)["__csrf"].orEmpty()
    }

    private suspend fun activeSession(pinned: Any?): Session {
        val active = lock.withLock { session }
        if (pinned != null && pinned !== active) throw NeriException(ErrorKind.LOGIN_REQUIRED, "the netease account changed")
        return active
    }

    /** 首页会下发 __csrf，没有它登录后的 weapi 会被拒 */
    private suspend fun fetchCsrf(target: Session) {
        val response = http.execute(
            HttpRequest("https://music.163.com/", headers = headers(cookies(target)))
        )
        lock.withLock { target.runtime.putAll(response.cookies.filterKeys { it in RUNTIME_COOKIES }) }
    }

    private suspend fun post(
        session: Session,
        url: String,
        form: Map<String, String>,
        headers: Map<String, String>? = null
    ): JsonObject {
        val response = http.execute(
            HttpRequest(
                url = url,
                method = "POST",
                headers = (headers ?: headers(cookies(session))) + ("Content-Type" to "application/x-www-form-urlencoded"),
                body = encodeQuery(form).encodeToByteArray()
            )
        ).requireSuccess("netease")
        lock.withLock { session.runtime.putAll(response.cookies.filterKeys { it in RUNTIME_COOKIES }) }
        return unwrapAbroad(parseJsonObject(response.text()))
    }

    private fun unwrapAbroad(root: JsonObject): JsonObject {
        val sealed = root.string("result")?.takeIf { root.bool("abroad") } ?: return root
        val plain = NeteaseCipher.decryptAbroad(sealed)
        // 解出来的只有 result 部分，外层业务码要保留
        val result = parseJsonObject(plain)
        return JsonObject(root + ("result" to result))
    }

    private fun headers(
        cookies: Map<String, String>,
        userAgent: String = USER_AGENT,
        referer: String = "https://music.163.com"
    ): Map<String, String> = buildMap {
        put("Accept", "*/*")
        put("Accept-Language", "zh-CN,zh-Hans;q=0.9")
        put("Referer", referer)
        put("User-Agent", userAgent)
        cookieHeader(cookies)?.let { put("Cookie", it) }
    }

    private companion object {
        val RUNTIME_COOKIES = setOf("__csrf", "NMTID")
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; NeriPlayer) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }
}

/** 写入以后用这个：没有业务码就不知道做没做成，不能当成做好了 */
internal fun JsonObject.requireNeteaseDone(label: String): JsonObject {
    if (int("code") == null) throw NeriException(ErrorKind.BAD_RESPONSE, "netease $label: no code")
    return requireNeteaseOk(label)
}

/** 业务码不是 200 时抛出，避免把风控当成“没有结果” */
internal fun JsonObject.requireNeteaseOk(label: String): JsonObject {
    val code = int("code") ?: return this
    if (code == 200) return this
    val kind = when (code) {
        301, 302, 50000005 -> ErrorKind.LOGIN_REQUIRED
        404 -> ErrorKind.UNAVAILABLE
        405, 406, 408, 415, 416, 460, 462, 512, -460, -447 -> ErrorKind.RATE_LIMITED
        else -> ErrorKind.BAD_RESPONSE
    }
    throw NeriException(kind, "netease $label: code=$code ${string("message") ?: string("msg").orEmpty()}")
}
