package moe.ouom.neriplayer.platform.youtube.api.transport

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.youtube.api.transport/YouTubeRequestSupport
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.platform.youtube.api.auth.normalized
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.youtube.api.auth.YouTubeCookieSupport
import moe.ouom.neriplayer.platform.youtube.api.auth.hasLoginCookies
import moe.ouom.neriplayer.platform.youtube.api.auth.parseCookieHeader
import moe.ouom.neriplayer.network.security.matchesRootDomain
import okhttp3.HttpUrl

const val YOUTUBE_MUSIC_MEDIA_URI_SCHEME: String = "ytmusic"
private const val YOUTUBE_MUSIC_MEDIA_URI_HOST: String = "video"
private const val YOUTUBE_MUSIC_SOCIALLY_CONSENTED_COOKIE: String = "SOCS=CAI"
private const val YOUTUBE_ROOT_DOMAIN: String = "youtube.com"
private const val YOUTUBE_SHORT_DOMAIN: String = "youtu.be"
private const val YOUTUBE_GOOGLEVIDEO_ROOT_DOMAIN: String = "googlevideo.com"
private const val YOUTUBE_INNERTUBE_HOST: String = "youtubei.googleapis.com"
private const val GOOGLE_ROOT_DOMAIN: String = "google.com"
private const val YOUTUBE_ACCOUNTS_HOST: String = "accounts.youtube.com"
private const val GOOGLE_ACCOUNTS_HOST: String = "accounts.google.com"
const val YOUTUBE_WEB_ORIGIN: String = "https://www.youtube.com"
const val YOUTUBE_DEFAULT_WEB_USER_AGENT: String =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/146.0.0.0 Safari/537.36"
// 登录 WebView 导航兜底 UA:设备默认 UA 不可用或剥离后为空时使用
// Google 对移动设备上呈现桌面 UA 的 WebView 判定为不安全浏览器并硬封锁,故兜底也用移动 Chrome UA
const val YOUTUBE_DEFAULT_MOBILE_WEB_USER_AGENT: String =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/146.0.0.0 Mobile Safari/537.36"
internal const val YOUTUBE_STREAM_ANDROID_USER_AGENT: String =
    "com.google.android.youtube/21.03.36 (Linux; U; Android 15; US) gzip"
internal const val YOUTUBE_STREAM_IOS_USER_AGENT: String =
    "com.google.ios.youtube/21.03.2(iPhone16,2; U; CPU iOS 18_7_2 like Mac OS X; US)"

private val YOUTUBE_GOOGLE_VIDEO_STRIPPED_HEADERS = setOf(
    "authorization",
    "cookie",
    "origin",
    "referer",
    "x-goog-api-format-version",
    "x-goog-authuser",
    "x-goog-visitor-id",
    "x-origin",
    "x-youtube-client-name",
    "x-youtube-client-version"
)

fun normalizeYouTubeHost(host: String?): String {
    return host
        ?.trim()
        ?.trimEnd('.')
        ?.lowercase(Locale.US)
        .orEmpty()
}

fun isYouTubeMusicHost(host: String?): Boolean {
    return normalizeYouTubeHost(host) == "music.youtube.com"
}

fun isYouTubePageHost(host: String?): Boolean {
    val normalizedHost = normalizeYouTubeHost(host)
    return normalizedHost == YOUTUBE_SHORT_DOMAIN ||
        normalizedHost.isExactOrSubdomainOf(YOUTUBE_ROOT_DOMAIN)
}

fun isYouTubeGoogleVideoHost(host: String?): Boolean {
    return normalizeYouTubeHost(host).isExactOrSubdomainOf(YOUTUBE_GOOGLEVIDEO_ROOT_DOMAIN)
}

fun isYouTubeInnertubeHost(host: String?): Boolean {
    return normalizeYouTubeHost(host) == YOUTUBE_INNERTUBE_HOST
}

fun isTrustedYouTubeHost(host: String?): Boolean {
    return isYouTubePageHost(host) ||
        isYouTubeGoogleVideoHost(host) ||
        isYouTubeInnertubeHost(host)
}

/**
 * 共享 OkHttp 拦截器要不要按 YouTube 页面请求改写 Cookie 等请求头; 明文请求一律不带
 *
 * accounts.youtube.com 只接会话轮换, 轮换请求自己挑好了要带的 cookie;
 * 被改写成整份存档后, 响应里的新 *PSIDTS 还会先被拦截器落盘, 轮换方的快照随之作废
 */
fun shouldApplyYouTubeRequestAuth(url: HttpUrl): Boolean {
    return url.isHttps && isTrustedYouTubeHost(url.host) && normalizeYouTubeHost(url.host) != YOUTUBE_ACCOUNTS_HOST
}

/**
 * 页面脚本发起的会话轮换
 *
 * 浏览器经 RotateCookiesPage 再调 RotateCookies 续期; 后台 WebView 里放行的话,
 * 新 *PSIDTS 只留在 WebView, 存档还拿着被顶掉的旧值发请求, 同一会话就分成了两条线
 */
fun isYouTubeSessionRotationRequest(host: String?, path: String?): Boolean {
    val normalizedHost = normalizeYouTubeHost(host)
    if (normalizedHost != YOUTUBE_ACCOUNTS_HOST && normalizedHost != GOOGLE_ACCOUNTS_HOST) {
        return false
    }
    val normalizedPath = path.orEmpty().trimEnd('/')
    return normalizedPath.equals("/RotateCookies", ignoreCase = true) ||
        normalizedPath.equals("/RotateCookiesPage", ignoreCase = true)
}

fun isTrustedYouTubeLoginHost(host: String?): Boolean {
    val normalizedHost = normalizeYouTubeHost(host)
    return isYouTubePageHost(normalizedHost) ||
        normalizedHost.isExactOrSubdomainOf(GOOGLE_ROOT_DOMAIN)
}

fun isTrustedYouTubeBootstrapHost(host: String?): Boolean {
    return isYouTubePageHost(host)
}

fun YouTubeAuthBundle.effectiveCookieHeader(): String {
    val normalized = normalized(savedAt = savedAt)
    val cookieMap = normalized.cookies.ifEmpty { parseCookieHeader(normalized.cookieHeader) }
    if (cookieMap.isEmpty()) {
        return normalized.cookieHeader.trim()
    }
    val sanitizedCookies = YouTubeCookieSupport.sanitizePersistedCookies(cookieMap)
    if (sanitizedCookies.isEmpty()) {
        return ""
    }
    val merged = LinkedHashMap(sanitizedCookies)
    if (merged["SOCS"].isNullOrBlank()) {
        merged["SOCS"] = "CAI"
    }
    return merged.entries.joinToString("; ") { (key, value) -> "$key=$value" }
}

fun YouTubeAuthBundle.resolveRequestUserAgent(): String {
    return userAgent
        .takeIf { it.isNotBlank() }
        ?: YOUTUBE_DEFAULT_WEB_USER_AGENT
}

fun YouTubeAuthBundle.resolveBootstrapUserAgent(): String {
    val candidate = resolveRequestUserAgent().trim()
    if (candidate.isBlank()) {
        return YOUTUBE_DEFAULT_WEB_USER_AGENT
    }
    val normalized = candidate.lowercase(Locale.US)
    return if (
        normalized.contains(" mobile") ||
        normalized.contains("android") ||
        normalized.contains("iphone") ||
        normalized.contains("ipad")
    ) {
        YOUTUBE_DEFAULT_WEB_USER_AGENT
    } else {
        candidate
    }
}

private val USER_AGENT_WHITESPACE_RUN = Regex("\\s+")

/**
 * 从 Android WebView 默认 UA 中剥掉 WebView 专属标记,使其接近真实移动 Chrome:
 * - "; wv" 是 WebView 身份标记
 * - "Version/4.0 " 是 WebView 内核版本标记
 *
 * Google 登录页对携带 WebView 标记的请求容易软性跳转到 Play/app,剥掉后更像移动浏览器
 * 入参为空时返回空串,由调用方决定兜底
 */
fun stripWebViewMarkersFromUserAgent(raw: String): String {
    if (raw.isBlank()) {
        return ""
    }
    return raw
        .replace("; wv", "")
        .replace("Version/4.0 ", "")
        .replace(USER_AGENT_WHITESPACE_RUN, " ")
        .trim()
}

/**
 * 计算登录 WebView 导航用的移动浏览器 UA:优先取剥掉 WebView 标记后的设备默认 UA,
 * 为空或不可用时回退到固定移动 Chrome 常量; 仅用于登录导航,不写入 auth bundle
 */
fun resolveYouTubeMobileWebLoginUserAgent(rawDefaultUserAgent: String?): String {
    return stripWebViewMarkersFromUserAgent(rawDefaultUserAgent.orEmpty())
        .ifBlank { YOUTUBE_DEFAULT_MOBILE_WEB_USER_AGENT }
}

fun YouTubeAuthBundle.buildBootstrapAuthFingerprint(
    origin: String = this.origin.ifBlank { YOUTUBE_MUSIC_ORIGIN }
): String {
    return buildAuthCacheFingerprint(
        userAgent = resolveBootstrapUserAgent(),
        origin = normalizeBootstrapFingerprintOrigin(origin)
    )
}

private fun normalizeBootstrapFingerprintOrigin(origin: String): String {
    val normalizedOrigin = origin.trim().removeSuffix("/").ifBlank { YOUTUBE_MUSIC_ORIGIN }
    val normalizedHost = runCatching { URI(normalizedOrigin).host }.getOrNull()
    return if (isYouTubePageHost(normalizedHost)) {
        YOUTUBE_MUSIC_ORIGIN
    } else {
        normalizedOrigin
    }
}

// LOGIN_INFO 和 SIDCC 经常会抖, 放进 fingerprint 会把可复用的播放缓存也清掉
private val YOUTUBE_AUTH_CACHE_STABLE_COOKIE_KEYS: List<String> = listOf(
    "SAPISID",
    "APISID",
    "__Secure-1PAPISID",
    "__Secure-3PAPISID",
    "SID",
    "HSID",
    "SSID",
    "LSID",
    "__Secure-1PSID",
    "__Secure-3PSID"
)

private fun YouTubeAuthBundle.stableAuthCacheCookieHeader(): String {
    val normalized = normalized(savedAt = savedAt)
    val cookieMap = normalized.cookies.ifEmpty { parseCookieHeader(normalized.cookieHeader) }
    if (cookieMap.isEmpty()) {
        return normalized.cookieHeader.trim()
    }
    val stableCookies = linkedMapOf<String, String>()
    YOUTUBE_AUTH_CACHE_STABLE_COOKIE_KEYS.forEach { key ->
        cookieMap[key]
            ?.takeIf(String::isNotBlank)
            ?.let { value -> stableCookies[key] = value }
    }
    if (stableCookies.isEmpty()) {
        // 游客态的访客 cookie 连 VISITOR_INFO1_LIVE 都会被响应反复换掉，拿它当指纹会让每次播放
        // 都清空 bootstrap 和 PoToken 会话；游客 bootstrap 自带 visitorData，按 TTL 过期即可
        return ""
    }
    return stableCookies.entries.joinToString("; ") { (key, value) -> "$key=$value" }
}

fun YouTubeAuthBundle.buildAuthCacheFingerprint(
    userAgent: String,
    origin: String = this.origin.ifBlank { YOUTUBE_MUSIC_ORIGIN }
): String {
    return buildString {
        append(stableAuthCacheCookieHeader())
        append('|')
        append(resolveXGoogAuthUser())
        append('|')
        append(origin.trim().ifBlank { YOUTUBE_MUSIC_ORIGIN })
        append('|')
        append(userAgent.trim())
    }
}

/**
 * 同一账号同一会话的身份键
 *
 * *PSIDTS 与 *SIDCC 每次续期都会变, 把它们算进身份会让一次续期看起来像换了账号
 */
fun YouTubeAuthBundle.accountSessionIdentity(): String {
    return buildString {
        append(stableAuthCacheCookieHeader())
        append('|')
        append(resolveXGoogAuthUser())
        if (!hasLoginCookies()) {
            append('|')
            append(authorization.trim())
        }
    }
}

fun YouTubeAuthBundle.storedXGoogAuthUser(): String {
    return xGoogAuthUser.trim()
}

fun YouTubeAuthBundle.resolveXGoogAuthUser(fallback: String = "0"): String {
    return storedXGoogAuthUser().ifBlank {
        fallback.trim().ifBlank { "0" }
    }
}

fun YouTubeAuthBundle.resolveAuthorizationHeader(
    origin: String = this.origin.ifBlank { YOUTUBE_MUSIC_ORIGIN },
    nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
    userSessionId: String = ""
): String {
    val cookies = normalized(savedAt = savedAt).cookies.ifEmpty { parseCookieHeader(cookieHeader) }
    val sapisid = firstNonBlank(
        cookies["SAPISID"],
        cookies["__Secure-3PAPISID"],
        cookies["__Secure-1PAPISID"],
        cookies["APISID"]
    )
    val sapisid1P = firstNonBlank(cookies["__Secure-1PAPISID"])
    val sapisid3P = firstNonBlank(cookies["__Secure-3PAPISID"])

    if (sapisid.isNullOrBlank() && sapisid1P.isNullOrBlank() && sapisid3P.isNullOrBlank()) {
        return authorization.takeIf { it.isNotBlank() }.orEmpty()
    }
    return buildList {
        sapisid?.let {
            add(
                buildSidAuthorization(
                    scheme = "SAPISIDHASH",
                    sid = it,
                    origin = origin,
                    nowEpochSeconds = nowEpochSeconds,
                    userSessionId = userSessionId
                )
            )
        }
        sapisid1P?.let {
            add(
                buildSidAuthorization(
                    scheme = "SAPISID1PHASH",
                    sid = it,
                    origin = origin,
                    nowEpochSeconds = nowEpochSeconds,
                    userSessionId = userSessionId
                )
            )
        }
        sapisid3P?.let {
            add(
                buildSidAuthorization(
                    scheme = "SAPISID3PHASH",
                    sid = it,
                    origin = origin,
                    nowEpochSeconds = nowEpochSeconds,
                    userSessionId = userSessionId
                )
            )
        }
    }.joinToString(" ")
}

fun YouTubeAuthBundle.buildYouTubePageRequestHeaders(
    original: Map<String, String> = emptyMap(),
    userAgent: String = resolveRequestUserAgent(),
    includeAuthUser: Boolean = false
): Map<String, String> {
    val headers = LinkedHashMap(original)
    val cookieHeader = appendYouTubeConsentCookie(effectiveCookieHeader())
    if (cookieHeader.isNotBlank()) {
        headers["Cookie"] = cookieHeader
    }
    headers.putIfAbsent("User-Agent", userAgent)
    if (includeAuthUser) {
        headers.putIfAbsent("X-Goog-AuthUser", resolveXGoogAuthUser())
    }
    return headers
}

fun YouTubeAuthBundle.buildYouTubeInnertubeRequestHeaders(
    original: Map<String, String> = emptyMap(),
    authorizationOrigin: String = origin.ifBlank { YOUTUBE_MUSIC_ORIGIN },
    includeAuthorization: Boolean = true,
    userSessionId: String = ""
): Map<String, String> {
    val headers = LinkedHashMap(original)
    val cookieHeader = appendYouTubeConsentCookie(effectiveCookieHeader())
    if (cookieHeader.isNotBlank()) {
        headers["Cookie"] = cookieHeader
    }
    headers.putIfAbsent("User-Agent", resolveRequestUserAgent())
    headers.putIfAbsent("X-Goog-AuthUser", resolveXGoogAuthUser())

    if (includeAuthorization) {
        val authorization = resolveAuthorizationHeader(
            origin = authorizationOrigin,
            userSessionId = userSessionId
        )
        if (authorization.isNotBlank()) {
            headers.putIfAbsent("Authorization", authorization)
        }
    }

    return headers
}

fun YouTubeAuthBundle.buildYouTubeStreamRequestHeaders(
    original: Map<String, String> = emptyMap(),
    refererOrigin: String = origin.ifBlank { YOUTUBE_MUSIC_ORIGIN },
    includeReferer: Boolean = true,
    streamUrl: String? = null
): Map<String, String> {
    // googlevideo/manifest 是跨域媒体请求, 不应继续附带 YouTube 登录态头
    val normalizedOrigin = normalizeYouTubeOriginValue(
        candidate = refererOrigin,
        fallbackOrigin = origin.ifBlank { YOUTUBE_MUSIC_ORIGIN }
    )
    val headers = LinkedHashMap<String, String>()
    original.forEach { (name, value) ->
        if (name.lowercase(Locale.US) !in YOUTUBE_GOOGLE_VIDEO_STRIPPED_HEADERS) {
            headers[name] = value
        }
    }
    headers.putIfAbsent("User-Agent", resolveYouTubeStreamUserAgent(streamUrl))
    headers.putIfAbsent("Origin", normalizedOrigin)
    if (includeReferer) {
        headers.putIfAbsent("Referer", "$normalizedOrigin/")
    }
    return headers
}

internal fun normalizeYouTubeOriginValue(
    candidate: String?,
    fallbackOrigin: String = YOUTUBE_MUSIC_ORIGIN
): String {
    val normalizedFallback = normalizeYouTubeOriginCandidate(fallbackOrigin)
    return normalizeYouTubeOriginCandidate(candidate) ?: normalizedFallback ?: YOUTUBE_MUSIC_ORIGIN
}

private fun normalizeYouTubeOriginCandidate(candidate: String?): String? {
    val rawValue = candidate
        ?.trim()
        ?.removeSuffix("/")
        ?.takeIf { it.isNotBlank() }
        ?: return null
    val uri = runCatching { URI(rawValue) }.getOrNull() ?: return null
    val scheme = uri.scheme
        ?.lowercase(Locale.US)
        ?.takeIf { it == "https" || it == "http" }
        ?: return null
    val host = normalizeYouTubeHost(uri.host).takeIf { it.isNotBlank() } ?: return null
    val portSuffix = uri.port.takeIf { it != -1 }?.let { ":$it" }.orEmpty()
    return "$scheme://$host$portSuffix"
}

fun YouTubeAuthBundle.resolveYouTubeStreamUserAgent(streamUrl: String?): String {
    val clientName = parseYouTubeStreamClientName(streamUrl)
    return when (clientName) {
        "IOS" -> YOUTUBE_STREAM_IOS_USER_AGENT
        "ANDROID", "ANDROID_TESTSUITE" -> YOUTUBE_STREAM_ANDROID_USER_AGENT
        else -> resolveBootstrapUserAgent()
    }
}

fun buildYouTubeMusicMediaUri(videoId: String, playlistId: String? = null): String {
    val encodedVideoId = videoId.urlEncode()
    return buildString {
        append("$YOUTUBE_MUSIC_MEDIA_URI_SCHEME://$YOUTUBE_MUSIC_MEDIA_URI_HOST/")
        append(encodedVideoId)
        if (!playlistId.isNullOrBlank()) {
            append("?playlistId=")
            append(playlistId.urlEncode())
        }
    }
}

fun extractYouTubeMusicVideoId(mediaUri: String?): String? {
    if (mediaUri.isNullOrBlank() || "//" !in mediaUri) {
        return null
    }

    return runCatching {
        when {
            mediaUri.startsWith("$YOUTUBE_MUSIC_MEDIA_URI_SCHEME://$YOUTUBE_MUSIC_MEDIA_URI_HOST/") -> {
                mediaUri
                    .removePrefix("$YOUTUBE_MUSIC_MEDIA_URI_SCHEME://$YOUTUBE_MUSIC_MEDIA_URI_HOST/")
                    .substringBefore('?')
                    .substringBefore('#')
                    .urlDecode()
                    .takeIf { it.isNotBlank() }
            }
            else -> {
                val uri = URI(mediaUri)
                val host = uri.host?.lowercase(Locale.US)
                when {
                    host == YOUTUBE_SHORT_DOMAIN -> {
                        uri.path
                            ?.trim('/')
                            ?.takeIf { it.isNotBlank() }
                    }
                    isYouTubePageHost(host) -> {
                        parseQueryParameters(uri.rawQuery)["v"]?.takeIf { it.isNotBlank() }
                    }
                    else -> null
                }
            }
        }
    }.getOrNull()
}

fun youtubeMusicThumbnailUrl(videoId: String): String {
    return "https://i.ytimg.com/vi/${videoId.trim()}/hqdefault.jpg"
}


fun stableYouTubeMusicId(value: String): Long {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .take(8)
        .toByteArray()
    var result = 0L
    digest.forEach { byte ->
        result = (result shl 8) or (byte.toLong() and 0xff)
    }
    return if (result == 0L) 1L else result
}

fun appendYouTubeConsentCookie(cookieHeader: String): String {
    if (cookieHeader.isBlank()) {
        return YOUTUBE_MUSIC_SOCIALLY_CONSENTED_COOKIE
    }
    if (cookieHeader.contains("SOCS=")) {
        return cookieHeader
    }
    return "$cookieHeader; $YOUTUBE_MUSIC_SOCIALLY_CONSENTED_COOKIE"
}

private fun parseQueryParameters(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrBlank()) {
        return emptyMap()
    }

    return rawQuery
        .split('&')
        .mapNotNull { segment ->
            val key = segment.substringBefore('=').urlDecode()
            if (key.isBlank()) {
                null
            } else {
                val value = segment.substringAfter('=', "").urlDecode()
                key to value
            }
        }
        .toMap()
}

private fun firstNonBlank(vararg values: String?): String? {
    return values.firstOrNull { !it.isNullOrBlank() }
}

private fun String.isExactOrSubdomainOf(rootDomain: String): Boolean {
    return matchesRootDomain(rootDomain)
}

private fun buildSidAuthorization(
    scheme: String,
    sid: String,
    origin: String,
    nowEpochSeconds: Long,
    userSessionId: String
): String {
    val additionalParts = linkedMapOf<String, String>()
    if (userSessionId.isNotBlank()) {
        additionalParts["u"] = userSessionId
    }
    val hashParts = mutableListOf<String>()
    if (additionalParts.isNotEmpty()) {
        hashParts += additionalParts.values.joinToString(":")
    }
    hashParts += nowEpochSeconds.toString()
    hashParts += sid
    hashParts += origin
    val digest = MessageDigest.getInstance("SHA-1")
        .digest(hashParts.joinToString(" ").toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(Locale.US, byte) }
    val headerParts = mutableListOf(nowEpochSeconds.toString(), digest)
    if (additionalParts.isNotEmpty()) {
        headerParts += additionalParts.keys.joinToString("")
    }
    return "$scheme ${headerParts.joinToString("_")}"
}

private fun parseYouTubeStreamClientName(streamUrl: String?): String? {
    if (streamUrl.isNullOrBlank()) {
        return null
    }
    val rawQuery = runCatching { URI(streamUrl).rawQuery }.getOrNull()
    return parseQueryParameters(rawQuery)["c"]
        ?.takeIf { it.isNotBlank() }
        ?.uppercase(Locale.US)
}

private const val YOUTUBE_STREAM_WEB_REMIX_CLIENT = "WEB_REMIX"

/**
 * 判断直链是否为"缺少 pot 的 WEB_REMIX googlevideo 直链"
 * WEB_REMIX 直链强依赖 pot:1 字节探活(Range: bytes=0-0)可通过
 * 但整段/全量 Range 下载缺 pot 会被 googlevideo 返回 403, 表现为"能播放却下载必失败"
 * 下载前用它过滤这类直链, 改走重解析(mint pot)或 HLS 兜底
 * 其它 client(ANDROID_MUSIC / TVHTML5 / IOS 等)的直链不需要 pot, 返回 false 以免误伤
 */
fun isYouTubeWebRemixDirectMissingPoToken(streamUrl: String?): Boolean {
    if (streamUrl.isNullOrBlank()) {
        return false
    }
    val uri = runCatching { URI(streamUrl) }.getOrNull() ?: return false
    if (!isYouTubeGoogleVideoHost(uri.host)) {
        return false
    }
    val query = parseQueryParameters(uri.rawQuery)
    val clientName = query["c"]?.takeIf { it.isNotBlank() }?.uppercase(Locale.US)
    if (clientName != YOUTUBE_STREAM_WEB_REMIX_CLIENT) {
        return false
    }
    return query["pot"].isNullOrBlank()
}

private fun String.urlEncode(): String = URLEncoder.encode(this, Charsets.UTF_8.name())

private fun String.urlDecode(): String = URLDecoder.decode(this, Charsets.UTF_8.name())
