package moe.ouom.neriplayer.platform.netease.api.auth

import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrHttpResult

import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.io.readBytesLimited
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.brotli.dec.BrotliInputStream
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream
import moe.ouom.neriplayer.network.http.logHttpDiagnostics

internal const val NETEASE_QR_ORIGIN = "https://music.163.com/"
private const val NETEASE_QR_SCAN_HOST = "music.163.com"
private const val NETEASE_APP_API_ORIGIN = "https://interface.music.163.com/"
private const val NETEASE_ACCOUNT_PATH = "/weapi/w/nuser/account/get"
private const val NETEASE_REFRESH_TOKEN_HEADER = "x-refresh-token"
private const val NETEASE_REFRESH_TOKEN_COOKIE = "MUSIC_U"
internal const val NETEASE_QR_LOG_TAG = "NERI-NeteaseQrClient"
private const val NETEASE_QR_MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
private const val NETEASE_QR_DESKTOP_UA =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/149.0.0.0 Safari/537.36 Edg/149.0.0.0"
private const val NETEASE_QR_PC_CLIENT_UA =
    "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/$NETEASE_QR_PC_CLIENT_VERSION"

/**
 * 以 music.163.com 网页身份发 weapi 请求，并持有登录过程中的 Cookie；
 * 扫码登录与手机号登录共用，保证两条路径的请求头、Cookie 与账号校验一致
 */
internal class NeteaseWebLoginTransport(baseClient: OkHttpClient? = null) {
    private val cookieStore: MutableMap<String, MutableList<Cookie>> = mutableMapOf()
    private val cookieLock = Any()
    private val http = (baseClient?.newBuilder() ?: OkHttpClient.Builder())
        .logHttpDiagnostics("netease-login")
        .cookieJar(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                synchronized(cookieLock) {
                    cookies.forEach { fresh ->
                        removeStoredCookie(fresh)
                        if (fresh.isUsableCookie()) {
                            cookieStore.getOrPut(fresh.domain) { mutableListOf() }.add(fresh)
                        }
                    }
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                return synchronized(cookieLock) {
                    val now = System.currentTimeMillis()
                    cookieStore.values.forEach { cookies ->
                        cookies.removeAll { it.expiresAt <= now }
                    }
                    cookieStore.values
                        .asSequence()
                        .flatMap { it.asSequence() }
                        .filter { it.expiresAt > now && it.matches(url) }
                        .toList()
                }
            }
        })
        .dns(NetworkDns)
        .proxySelector(DynamicProxySelector)
        .build()

    /** 复用同一个连接池、但 Cookie 完全独立的另一份传输，给下一次登录尝试用 */
    internal fun fork(): NeteaseWebLoginTransport = NeteaseWebLoginTransport(http)

    internal fun reset() {
        synchronized(cookieLock) {
            cookieStore.clear()
        }
        NPLogger.d(NETEASE_QR_LOG_TAG, "Reset QR login cookie store")
    }

    internal fun currentCookies(): Map<String, String> {
        return synchronized(cookieLock) {
            val result = linkedMapOf<String, String>()
            cookieStore.values.forEach { cookies ->
                cookies.forEach { cookie -> result[cookie.name] = cookie.value }
            }
            result
        }
    }

    internal fun executeWeApiJsonPost(
        path: String,
        params: Map<String, Any>,
        headers: Map<String, String> = emptyMap(),
        logBody: Boolean = true
    ): JSONObject {
        val raw = executeWeApiPost(path, params, headers, logBody).text
        if (raw.isBlank()) {
            throw IOException("Empty NetEase QR login response")
        }
        if (logBody) return JSONObject(raw)
        // JSONException 的消息会带上原始响应
        return try {
            JSONObject(raw)
        } catch (_: JSONException) {
            throw IOException("NetEase login response is not JSON (${raw.length} chars)")
        }
    }

    /** 登录与账号响应含手机号、昵称等信息，[logBody] 为 false 时日志和异常都只记长度 */
    internal fun executeWeApiPost(
        path: String,
        params: Map<String, Any>,
        headers: Map<String, String> = emptyMap(),
        logBody: Boolean = true
    ): NeteaseQrHttpResult {
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "HTTP POST path=$path params=${params.keys} headers=${headers.keys}"
        )
        val url = NETEASE_QR_ORIGIN.toHttpUrl()
            .newBuilder()
            .encodedPath(path)
            .applyCsrfIfNeeded(path, params)
            .build()

        val encryptedParams = NeteaseCrypto.weApiEncrypt(params)
        val formBodyBuilder = FormBody.Builder(StandardCharsets.UTF_8)
        encryptedParams.forEach { (key, value) -> formBodyBuilder.add(key, value) }

        val requestBuilder = Request.Builder()
            .url(url)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "gzip, br")
            .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
            .header("Referer", NETEASE_QR_ORIGIN)
            .header("Origin", NETEASE_QR_ORIGIN.removeSuffix("/"))
            .header("User-Agent", NETEASE_QR_DESKTOP_UA)
            .header("x-os", "web")
            .header("x-channelsource", "undefined")
            .header("nm-gcore-status", "1")
            .post(formBodyBuilder.build())
        headers.forEach { (key, value) -> requestBuilder.header(key, value) }
        return execute(requestBuilder.build(), path, logBody)
    }

    /**
     * 以桌面客户端身份发 eapi 请求，[path] 形如 `/eapi/login/qrcode/unikey`。
     * 和这份传输的网页端请求共用一个 Cookie 罐，登录确认后下发的凭据两边都能读到
     */
    internal fun executeEApiPost(path: String, params: Map<String, Any>): NeteaseQrHttpResult {
        NPLogger.d(NETEASE_QR_LOG_TAG, "HTTP POST path=$path params=${params.keys}")
        val formBodyBuilder = FormBody.Builder(StandardCharsets.UTF_8)
        NeteaseCrypto.eApiEncrypt(path, params).forEach { (key, value) -> formBodyBuilder.add(key, value) }
        val request = Request.Builder()
            .url(NETEASE_APP_API_ORIGIN.toHttpUrl().newBuilder().encodedPath(path).build())
            .header("Accept", "*/*")
            .header("Accept-Encoding", "gzip, br")
            .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
            .header("Referer", NETEASE_QR_ORIGIN)
            .header("User-Agent", NETEASE_QR_PC_CLIENT_UA)
            .post(formBodyBuilder.build())
            .build()
        return execute(request, path, logBody = true)
    }

    private fun execute(request: Request, path: String, logBody: Boolean): NeteaseQrHttpResult {
        http.newCall(request).execute().use { response ->
            val text = response.readBodyText()
            NPLogger.d(
                NETEASE_QR_LOG_TAG,
                "HTTP POST done path=$path status=${response.code} " +
                    "refreshTokenLength=${response.header(NETEASE_REFRESH_TOKEN_HEADER).orEmpty().length} " +
                    if (logBody) "bodyPreview=${text.compactForLog()}" else "bodyLength=${text.length}"
            )
            if (!response.isSuccessful) {
                throw IOException(if (logBody) "HTTP ${response.code}: $text" else "HTTP ${response.code}")
            }
            return NeteaseQrHttpResult(
                text = text,
                refreshToken = response.header(NETEASE_REFRESH_TOKEN_HEADER).orEmpty()
            )
        }
    }

    private fun verifyAccountIfPossible(): Map<String, String> {
        val snapshot = currentCookies()
        val csrf = snapshot["__csrf"].orEmpty()
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Verify account start csrfPresent=${csrf.isNotBlank()} cookieKeys=${snapshot.keys}"
        )
        val params = buildNeteaseQrAccountParams(csrf)
        return runCatching {
            val json = executeWeApiJsonPost(NETEASE_ACCOUNT_PATH, params, logBody = false)
            val hasAccount = json.optJSONObject("account") != null || json.optJSONObject("profile") != null
            NPLogger.d(
                NETEASE_QR_LOG_TAG,
                "Verify account result code=${json.optInt("code", -1)} hasAccount=$hasAccount " +
                    "cookieKeys=${currentCookies().keys}"
            )
            if (json.optInt("code", -1) == 200 && hasAccount) {
                currentCookies()
            } else {
                emptyMap()
            }
        }.onFailure { error ->
            NPLogger.w(NETEASE_QR_LOG_TAG, "Verify account failed", error)
        }.getOrDefault(emptyMap())
    }

    /**
     * 扫码登录在账号接口确认失败时仍保留凭据（沿用原行为）；
     * 手机号登录传 requireAccount，只保存账号接口确认过的 Cookie
     */
    internal fun verifyConfirmedLogin(refreshToken: String, requireAccount: Boolean = false): Map<String, String> {
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Verify confirmed login start refreshTokenLength=${refreshToken.length} " +
                "cookieKeys=${currentCookies().keys}"
        )
        val directCookies = verifyAccountIfPossible()
        if (directCookies.isNotEmpty()) {
            NPLogger.d(NETEASE_QR_LOG_TAG, "Verify confirmed login succeeded with direct cookies")
            return directCookies
        }

        val credentialCookies = mergeNeteaseQrCredentialCookies(currentCookies(), refreshToken)
        if (credentialCookies[NETEASE_REFRESH_TOKEN_COOKIE].isNullOrBlank()) {
            NPLogger.d(
                NETEASE_QR_LOG_TAG,
                "Verify confirmed login stop because no refresh credential is available"
            )
            return emptyMap()
        }

        seedCookieStoreFromSnapshot(credentialCookies)
        val refreshedCookies = verifyAccountIfPossible()
        if (refreshedCookies.isNotEmpty()) {
            NPLogger.d(NETEASE_QR_LOG_TAG, "Verify confirmed login succeeded after refresh token fallback")
            return refreshedCookies
        }
        if (requireAccount) {
            NPLogger.w(NETEASE_QR_LOG_TAG, "Verify confirmed login drops credentials because the account check failed")
            return emptyMap()
        }
        NPLogger.d(
            NETEASE_QR_LOG_TAG,
            "Verify confirmed login keeps QR credential after best-effort account check failed"
        )
        return credentialCookies
    }

    private fun HttpUrl.Builder.applyCsrfIfNeeded(
        path: String,
        params: Map<String, Any>
    ): HttpUrl.Builder {
        if (path != NETEASE_ACCOUNT_PATH) {
            return this
        }
        val csrf = params["csrf_token"]?.toString().orEmpty()
        if (csrf.isNotBlank()) {
            addQueryParameter("csrf_token", csrf)
        }
        return this
    }

    private fun okhttp3.Response.readBodyText(): String {
        val responseBody = body
        val encoding = header("Content-Encoding")?.lowercase(Locale.getDefault())
        val bytes = when (encoding) {
            "br" -> BrotliInputStream(responseBody.byteStream()).use { it.readBytesLimited(NETEASE_QR_MAX_RESPONSE_BYTES) }
            "gzip" -> GZIPInputStream(responseBody.byteStream()).use { it.readBytesLimited(NETEASE_QR_MAX_RESPONSE_BYTES) }
            else -> responseBody.byteStream().use { it.readBytesLimited(NETEASE_QR_MAX_RESPONSE_BYTES) }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    internal fun seedCookieStoreFromSnapshot(cookies: Map<String, String>) {
        if (cookies.isEmpty()) {
            NPLogger.d(NETEASE_QR_LOG_TAG, "No WebView cookies available for QR seed")
            return
        }
        synchronized(cookieLock) {
            val hostCookies = cookieStore.getOrPut(NETEASE_QR_SCAN_HOST) { mutableListOf() }
            cookies.forEach { (name, value) ->
                if (name.isBlank() || value.isBlank()) {
                    return@forEach
                }
                val cookie = Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain(NETEASE_QR_SCAN_HOST)
                    .path("/")
                    .build()
                hostCookies.removeAll { it.sameCookieIdentity(cookie) }
                hostCookies.add(cookie)
            }
        }
        NPLogger.d(NETEASE_QR_LOG_TAG, "Seeded QR cookie store keys=${cookies.keys}")
    }

    private fun removeStoredCookie(cookie: Cookie) {
        cookieStore.values.forEach { cookies ->
            cookies.removeAll { it.sameCookieIdentity(cookie) }
        }
    }

    private fun Cookie.isUsableCookie(): Boolean {
        return value.isNotBlank() && expiresAt > System.currentTimeMillis()
    }

    private fun Cookie.sameCookieIdentity(other: Cookie): Boolean {
        return name == other.name && domain == other.domain && path == other.path
    }

    private fun String.compactForLog(maxLength: Int = 200): String {
        val compact = replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
        if (compact.length <= maxLength) {
            return compact
        }
        return compact.take(maxLength) + "..."
    }
}
