package moe.ouom.neriplayer.platform.netease.api.client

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
 * File: moe.ouom.neriplayer.core.api.netease/NeteaseRequestSession
 */

import androidx.annotation.VisibleForTesting
import java.security.SecureRandom
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.http.logHttpDiagnostics
import moe.ouom.neriplayer.network.http.sendingOnce
import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol

private const val NETEASE_REQUEST_OS = "pc"
private const val NETEASE_REQUEST_APP_VERSION = "8.10.35"

internal fun mergeNeteaseRequestCookies(
    persistedCookies: Map<String, String>,
    runtimeCookies: Map<String, String>,
    requestContextCookies: Map<String, String> = emptyMap()
): Map<String, String> {
    return LinkedHashMap<String, String>().apply {
        requestContextCookies.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) {
                put(name, value)
            }
        }
        persistedCookies.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) {
                put(name, value)
            }
        }
        runtimeCookies.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) {
                put(name, value)
            }
        }
        putIfAbsent("os", "pc")
        putIfAbsent("appver", "8.10.35")
    }
}

fun mergeNeteaseSessionCookies(
    persistedCookies: Map<String, String>,
    runtimeCookies: Map<String, String>
): Map<String, String> {
    val result = persistedCookies.toMutableMap()
    listOf("NMTID", "__csrf").forEach { name ->
        runtimeCookies[name]
            ?.takeIf(String::isNotBlank)
            ?.let { value -> result[name] = value }
    }
    return result
}

internal fun shouldPreheatNeteaseWeapiSession(
    persistedCookies: Map<String, String>,
    requestCookies: Map<String, String>,
    usePersistedCookies: Boolean
): Boolean {
    return usePersistedCookies &&
        !persistedCookies["MUSIC_U"].isNullOrBlank() &&
        requestCookies["__csrf"].isNullOrBlank()
}

private fun newNeteaseSessionCookieValue(): String {
    val bytes = ByteArray(16)
    SecureRandom().nextBytes(bytes)
    val hex = "0123456789abcdef"
    return buildString(bytes.size * 2) {
        bytes.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 0x0f])
        }
    }
}

private fun normalizeNeteasePersistedCookies(cookies: Map<String, String>): Map<String, String> {
    return cookies.toMutableMap().apply {
        putIfAbsent("os", NETEASE_REQUEST_OS)
        putIfAbsent("appver", NETEASE_REQUEST_APP_VERSION)
    }.toMap()
}

private fun neteaseAuthCookieFingerprint(cookies: Map<String, String>): String {
    return cookies
        .filterKeys { key ->
            key !in setOf("NMTID", "__csrf", "_ntes_nuid", "__remember_me", "os", "appver")
        }
        .entries
        .sortedBy { entry -> entry.key }
        .joinToString("\u0000") { entry -> "${entry.key}=${entry.value}" }
}

internal class NeteaseRequestSession(
    initialPersistedCookies: Map<String, String>
) {
    private val cookieStore: MutableMap<String, MutableList<Cookie>> = mutableMapOf()
    private val cookieLock = Any()
    private var persistedCookies = initialPersistedCookies
    private val requestContextCookies = mapOf(
        "__remember_me" to "true",
        "_ntes_nuid" to newNeteaseSessionCookieValue(),
        "NMTID" to newNeteaseSessionCookieValue()
    )
    internal val personalizedSessionLock = Any()
    private var preheatedAuthCookieFingerprint: String? = null

    internal val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            saveResponseCookies(cookies)
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            return requestCookiesForUrl(url)
                .map { (name, value) ->
                    Cookie.Builder()
                        .name(name)
                        .value(value)
                        .hostOnlyDomain(url.host)
                        .path("/")
                        .build()
                }
        }
    }

    internal var okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .logHttpDiagnostics("netease")
        .cookieJar(cookieJar)
        // use a dynamic ProxySelector so bypass can be toggled at runtime
        .dns(NetworkDns)
        .proxySelector(DynamicProxySelector)
        .build()
        private set
    internal fun evictConnections() {
        okHttpClient.connectionPool.evictAll()
    }

    internal val http1RetryClient: OkHttpClient = okHttpClient.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()

    /** 往账号里写又不能重复的请求用它 */
    internal val onceClient: OkHttpClient by lazy { okHttpClient.sendingOnce() }

    @VisibleForTesting
    internal fun setOkHttpClientForTest(client: OkHttpClient) {
        okHttpClient = client
    }

    fun hasLogin(): Boolean = synchronized(cookieLock) {
        !persistedCookies["MUSIC_U"].isNullOrBlank()
    }

    fun persistedCookiesSnapshot(): Map<String, String> = synchronized(cookieLock) {
        persistedCookies
    }

    fun authCookieFingerprint(): String = synchronized(cookieLock) {
        neteaseAuthCookieFingerprint(persistedCookies)
    }

    fun replacePersistedCookies(snapshot: Map<String, String>) {
        synchronized(cookieLock) {
            persistedCookies = snapshot
            cookieStore.clear()
            seedCookieJarFromPersistedLocked("music.163.com", snapshot)
            seedCookieJarFromPersistedLocked("interface.music.163.com", snapshot)
            preheatedAuthCookieFingerprint = null
        }
    }

    init {
        synchronized(cookieLock) {
            seedCookieJarFromPersistedLocked("music.163.com", persistedCookies)
            seedCookieJarFromPersistedLocked("interface.music.163.com", persistedCookies)
        }
    }

    private fun seedCookieJarFromPersistedLocked(
        host: String,
        snapshot: Map<String, String>
    ) {
        val list = cookieStore.getOrPut(host) { mutableListOf() }
        snapshot.forEach { (name, value) ->
            val c = Cookie.Builder()
                .name(name)
                .value(value)
                .domain(host)    // 域 Cookie
                .path("/")
                .build()
            list.removeAll { it.sameCookieIdentity(c) }
            list.add(c)
        }
    }

    fun cookiesSnapshot(): Map<String, String> {
        return synchronized(cookieLock) {
            evictExpiredCookiesLocked()
            val result = LinkedHashMap<String, String>()
            cookieStore.values.forEach { list -> list.forEach { cookie -> result[cookie.name] = cookie.value } }
            result
        }
    }

    fun requestCookiesForUrl(requestUrl: HttpUrl): Map<String, String> {
        return synchronized(cookieLock) {
            requestCookiesForUrlLocked(requestUrl)
        }
    }

    fun hasPreheatedPersonalizedSession(
        fingerprint: String,
        requestUrl: HttpUrl
    ): Boolean {
        synchronized(cookieLock) {
            return preheatedAuthCookieFingerprint == fingerprint &&
                !requestCookiesForUrlLocked(requestUrl)["__csrf"].isNullOrBlank()
        }
    }

    fun markPersonalizedSessionPreheated(
        fingerprint: String,
        requestUrl: HttpUrl
    ) {
        synchronized(cookieLock) {
            preheatedAuthCookieFingerprint = if (
                neteaseAuthCookieFingerprint(persistedCookies) == fingerprint &&
                !requestCookiesForUrlLocked(requestUrl)["__csrf"].isNullOrBlank()
            ) {
                fingerprint
            } else {
                null
            }
        }
    }

    fun needsWeapiSessionPreheat(
        requestUrl: HttpUrl,
        usePersistedCookies: Boolean
    ): Boolean {
        return synchronized(cookieLock) {
            shouldPreheatNeteaseWeapiSession(
                persistedCookies = persistedCookies,
                requestCookies = requestCookiesForUrlLocked(requestUrl),
                usePersistedCookies = usePersistedCookies
            )
        }
    }

    private fun saveResponseCookies(cookies: List<Cookie>) {
        synchronized(cookieLock) {
            cookies.forEach { fresh ->
                removeStoredCookie(fresh)
                if (fresh.isUsableCookie()) {
                    cookieStore.getOrPut(fresh.domain) { mutableListOf() }.add(fresh)
                }
            }
        }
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

    private fun requestCookiesForUrlLocked(requestUrl: HttpUrl): Map<String, String> {
        evictExpiredCookiesLocked()
        val storedCookies = LinkedHashMap<String, String>()
        cookieStore.values
            .asSequence()
            .flatMap { it.asSequence() }
            .filter { cookie -> cookie.matches(requestUrl) }
            .sortedWith(
                compareBy<Cookie> { cookie -> cookie.domain.length }
                    .thenBy { cookie -> cookie.path.length }
                    .thenBy { cookie -> cookie.name }
            )
            .forEach { cookie -> storedCookies[cookie.name] = cookie.value }
        return mergeNeteaseRequestCookies(
            persistedCookies = persistedCookies,
            runtimeCookies = storedCookies,
            requestContextCookies = requestContextCookies
        )
    }

    private fun evictExpiredCookiesLocked() {
        val now = System.currentTimeMillis()
        cookieStore.values.forEach { cookies ->
            cookies.removeAll { it.expiresAt <= now }
        }
    }
}

internal class NeteaseRequestSessionStore(initialCookies: Map<String, String> = emptyMap()) {
    private val sessionLock = Any()

    @Volatile
    private var activeSession = NeteaseRequestSession(normalizeNeteasePersistedCookies(initialCookies))

    fun currentSession(): NeteaseRequestSession = activeSession

    fun setPersistedCookies(cookies: Map<String, String>): NeteaseRequestSession {
        val snapshot = normalizeNeteasePersistedCookies(cookies)
        return synchronized(sessionLock) {
            val current = activeSession
            if (current.persistedCookiesSnapshot() == snapshot) {
                return@synchronized current
            }
            if (current.authCookieFingerprint() != neteaseAuthCookieFingerprint(snapshot)) {
                current.evictConnections()
                NeteaseRequestSession(snapshot).also { replacement ->
                    activeSession = replacement; NPLogger.i("NERI-NeteaseClient", "login identity replaced: hasMusicU=${!snapshot["MUSIC_U"].isNullOrBlank()}, keys=${snapshot.keys}")
                }
            } else {
                current.replacePersistedCookies(snapshot)
                current
            }
        }
    }

    fun logout() {
        synchronized(sessionLock) {
            activeSession.evictConnections()
            activeSession = NeteaseRequestSession(emptyMap())
        }
    }
}
