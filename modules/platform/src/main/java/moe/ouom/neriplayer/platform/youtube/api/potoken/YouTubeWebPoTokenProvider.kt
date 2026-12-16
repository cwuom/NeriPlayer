package moe.ouom.neriplayer.platform.youtube.api.potoken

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
 * File: moe.ouom.neriplayer.platform.youtube.api.potoken/YouTubeWebPoTokenProvider
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.platform.youtube.api.auth.normalized
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import moe.ouom.neriplayer.network.weblogin.WebViewNetworkRoute
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import androidx.webkit.ScriptHandler
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.youtube.api.transport.buildBootstrapAuthFingerprint
import moe.ouom.neriplayer.platform.youtube.api.transport.isTrustedYouTubeBootstrapHost
import moe.ouom.neriplayer.platform.youtube.api.transport.resolveBootstrapUserAgent
import moe.ouom.neriplayer.platform.youtube.api.web.installYouTubeBackgroundWebViewGuard
import moe.ouom.neriplayer.platform.youtube.api.web.interceptYouTubeSessionRotation
import moe.ouom.neriplayer.platform.youtube.api.web.removeYouTubeBackgroundWebViewGuard
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.security.isAllowedMainFrameRequest
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 发起 /player 请求的那份会话
 *
 * 页面不要求按 videoId 绑定时, GVS PoToken 要绑 /player 请求自己的身份 (yt-dlp 也是这么做的):
 * 确认登录用 DATASYNC_ID, 否则用请求里的 visitorData. WebView 页面的 cookie 不一定和 bootstrap 同步,
 * 游客态页面同样带着 "V…||" 形式的 DATASYNC_ID, 拿页面身份去绑会和请求对不上
 */
data class YouTubeGvsPoTokenSession(
    val visitorData: String,
    /** 只有 bootstrap 确认 LOGGED_IN 时才非空 */
    val dataSyncId: String = "",
    val remoteHost: String = ""
) {
    val identity: String
        get() = dataSyncId.ifBlank { visitorData }
}

interface YouTubePoTokenProvider {
    /**
     * @return 页面能铸 token 时为 true，页面缺 ytcfg 或 WebPoClient 时为 false；
     * 没拿到页面（正忙、前台登录中、WebView 起不来）时为 null，这说明不了会话铸不出 token
     */
    suspend fun warmSession(): Boolean?

    suspend fun getWebRemixGvsPoToken(
        videoId: String,
        session: YouTubeGvsPoTokenSession,
        forceRefresh: Boolean = false
    ): String?

    /** googlevideo 已经拒绝过的 token, 缓存里再留着, 下次解析还会把它拼进直链 */
    fun invalidateGvsPoToken(token: String) {}

    fun clearSession() {}
}

internal fun resolveYouTubeGvsContentBinding(
    videoId: String,
    bindsToVideoId: Boolean,
    session: YouTubeGvsPoTokenSession
): String? {
    val binding = if (bindsToVideoId) videoId else session.identity
    return binding.takeIf { it.isNotBlank() }
}

private const val YOUTUBE_WEB_PO_WARM_BOOTSTRAP_URL = "https://music.youtube.com/"
private const val YOUTUBE_WEB_PO_FOREGROUND_BOOTSTRAP_URL = "https://www.youtube.com/?themeRefresh=1"

internal fun resolveWebPoBootstrapUrls(backgroundWarmup: Boolean): List<String> {
    return if (backgroundWarmup) {
        listOf(YOUTUBE_WEB_PO_WARM_BOOTSTRAP_URL)
    } else {
        listOf(
            YOUTUBE_WEB_PO_FOREGROUND_BOOTSTRAP_URL,
            YOUTUBE_WEB_PO_WARM_BOOTSTRAP_URL
        )
    }
}

private data class WebPoPageSnapshot(
    val readyState: String = "",
    val hasYtcfg: Boolean = false,
    val hasWebPoClient: Boolean = false,
    val bindsGvsTokenToVideoId: Boolean = false
)

internal data class CachedWebPoToken(
    val token: String,
    val expiresAtMs: Long
)

/**
 * 绑定不带 videoId 时, 整场会话共用一个 token
 *
 * 这种情况下换一首歌本来什么都不用做, 但缓存只按 videoId 建索引, 新歌一律落到
 * 起 WebView 重铸那条路上; 用这个键把会话级 token 单独记一份, 换歌就能直接命中
 */
internal fun buildYouTubePoTokenSessionKey(
    remoteHost: String,
    authFingerprint: String,
    sessionIdentity: String
): String = "$remoteHost|$authFingerprint|$sessionIdentity"

/** 被拒的 token 连同指向它的索引一起清掉, 下一次请求才会回到铸造路径 */
internal fun removeRejectedYouTubePoToken(
    token: String,
    tokens: MutableMap<String, CachedWebPoToken>,
    indexes: List<MutableMap<String, String>>
): Boolean {
    if (token.isBlank()) return false
    val removed = tokens.entries.removeAll { it.value.token == token }
    indexes.forEach { index -> index.entries.removeAll { it.value !in tokens } }
    return removed
}

/** 取出还没过期的那份, 顺便把找不到和已过期两种情况收敛成一个出口 */
internal fun selectUsableYouTubePoToken(
    cacheKey: String?,
    tokens: Map<String, CachedWebPoToken>,
    nowMs: Long
): Pair<String, CachedWebPoToken>? {
    val key = cacheKey?.takeIf { it.isNotBlank() } ?: return null
    val token = tokens[key]?.takeIf { it.expiresAtMs > nowMs && it.token.isNotBlank() } ?: return null
    return key to token
}

private data class WebPoMintResult(
    val status: String = "",
    val token: String = "",
    val error: String = ""
)

internal fun buildYouTubeWebPoAuthFingerprint(auth: YouTubeAuthBundle): String {
    return auth.buildBootstrapAuthFingerprint()
}

class YouTubeWebPoTokenProvider(
    context: Context,
    private val authProvider: () -> YouTubeAuthBundle,
    private val webSession: YouTubeWebSession
) : YouTubePoTokenProvider {
    companion object {
        private const val TAG = "YouTubeWebPoToken"
        private const val JS_BRIDGE_NAME = "__NERI_YT_WEBPO_BRIDGE__"
        private const val FOREGROUND_PAGE_PREPARE_ATTEMPTS = 3
        private const val FORCE_REFRESH_PAGE_PREPARE_ATTEMPTS = 5
        private const val BACKGROUND_PAGE_PREPARE_ATTEMPTS = 8
        private const val PAGE_PREPARE_BACKOFF_MS = 500L
        private const val PAGE_READY_UNAVAILABLE_THRESHOLD = 2
        private const val MINT_ATTEMPTS = 10
        private const val MINT_BACKOFF_MS = 1_000L
        private const val WEBVIEW_RELOAD_TTL_MS = 20L * 60L * 1000L
        private const val TOKEN_TTL_MS = 6L * 60L * 60L * 1000L
        private const val ASYNC_SCRIPT_TIMEOUT_MS = 20_000L
        private const val TOKEN_CACHE_MAX_SIZE = 16
        private const val UNAVAILABLE_LOG_INTERVAL_MS = 10L * 60L * 1000L
    }

    private val applicationContext = context.applicationContext
    private val accessMutex = Mutex()
    private val tokenCache = linkedMapOf<String, CachedWebPoToken>()
    /** videoId 维度的缓存键索引，用于在不碰 WebView 的前提下命中已有 token */
    private val cacheKeyIndex = linkedMapOf<String, String>()

    /** 会话维度的缓存键, 只在铸造时确认过绑定不含 videoId 才会记进来 */
    private val sessionScopedCacheKeys = linkedMapOf<String, String>()
    private val pendingBridgeResults = linkedMapOf<String, CompletableDeferred<String>>()
    private val pendingEvaluateResults = linkedSetOf<CompletableDeferred<String?>>()

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var backgroundWebViewGuard: ScriptHandler? = null

    @Volatile
    private var preparedCookieFingerprint: String? = null

    @Volatile
    private var preparedAtMs: Long = 0L

    @Volatile
    private var preparedUrl: String = YOUTUBE_WEB_PO_WARM_BOOTSTRAP_URL

    @Volatile
    private var sessionGeneration: Long = 0L

    @Volatile
    private var lastUnavailableLogAtMs: Long = 0L

    @get:VisibleForTesting
    internal val webViewForTest: WebView?
        get() = webView

    @VisibleForTesting
    internal suspend fun ensureWebViewForTest(): WebView? = ensureWebView()

    override suspend fun warmSession(): Boolean? {
        // 未登录的 web GVS 更依赖 PoToken，按登录态早退会让匿名用户每次首播冷铸 token
        val auth = authProvider().normalized()
        if (webSession.isForegroundLoginActive) {
            NPLogger.d(TAG, "warmSession skipped because ${webSession.foregroundLoginSkipReason}")
            return null
        }
        if (!accessMutex.tryLock()) {
            NPLogger.d(TAG, "warmSession skipped because provider is busy")
            return null
        }
        val startedAtMs = System.currentTimeMillis()
        try {
            if (webSession.isForegroundLoginActive) {
                NPLogger.d(TAG, "warmSession skipped because ${webSession.foregroundLoginSkipReason}")
                return null
            }
            val preparedPage = try {
                ensurePreparedPage(
                    auth = auth,
                    authFingerprint = buildAuthFingerprint(auth),
                    forceRefresh = false,
                    maxAttempts = BACKGROUND_PAGE_PREPARE_ATTEMPTS,
                    bootstrapUrls = resolveWebPoBootstrapUrls(backgroundWarmup = true)
                )
            } finally {
                setWebViewActive(active = false)
            }
            // 缺 WebPoClient 时也会拿到快照, 只看非空会把铸不出 token 的页面报成 ready;
            // 没有快照时 (准备途中进了前台登录等) 不能报成 false, 否则会白白开启半小时 tokenless 优先
            val ready = preparedPage?.let { it.hasYtcfg && it.hasWebPoClient }
            NPLogger.d(TAG, "warmSession completed ready=$ready elapsedMs=${System.currentTimeMillis() - startedAtMs}")
            return ready
        } finally {
            accessMutex.unlock()
        }
    }

    override fun clearSession() {
        sessionGeneration += 1L
        synchronized(tokenCache) {
            tokenCache.clear()
            cacheKeyIndex.clear()
            sessionScopedCacheKeys.clear()
        }
        preparedCookieFingerprint = null
        preparedAtMs = 0L
        preparedUrl = YOUTUBE_WEB_PO_WARM_BOOTSTRAP_URL
        destroyPreparedWebViewAsync()
    }

    override fun invalidateGvsPoToken(token: String) {
        val removed = synchronized(tokenCache) {
            removeRejectedYouTubePoToken(
                token = token,
                tokens = tokenCache,
                indexes = listOf(cacheKeyIndex, sessionScopedCacheKeys)
            )
        }
        if (removed) {
            NPLogger.w(TAG, "GVS PO token rejected by googlevideo, dropped from cache")
        }
    }

    override suspend fun getWebRemixGvsPoToken(
        videoId: String,
        session: YouTubeGvsPoTokenSession,
        forceRefresh: Boolean
    ): String? {
        val auth = authProvider().normalized()
        val requestGeneration = sessionGeneration
        val startedAtMs = System.currentTimeMillis()
        val remoteHost = session.remoteHost
        if (webSession.isForegroundLoginActive) {
            NPLogger.d(TAG, "GVS PO token skipped because ${webSession.foregroundLoginSkipReason} videoId=$videoId")
            return null
        }
        // 查缓存不需要 WebView, 挤在 accessMutex 后面只会让命中排在整页预热之后
        if (!forceRefresh) {
            lookupCachedGvsPoToken(
                videoId = videoId,
                remoteHost = remoteHost,
                authFingerprint = buildAuthFingerprint(auth),
                sessionIdentity = session.identity,
                nowMs = System.currentTimeMillis()
            )?.let { token ->
                NPLogger.d(
                    TAG,
                    "GVS PO token cache hit before lock videoId=$videoId elapsedMs=${System.currentTimeMillis() - startedAtMs}"
                )
                return token
            }
        }
        return accessMutex.withLock {
            try {
                if (requestGeneration != sessionGeneration) {
                    return@withLock null
                }
                if (webSession.isForegroundLoginActive) {
                    NPLogger.d(TAG, "GVS PO token skipped because ${webSession.foregroundLoginSkipReason} videoId=$videoId")
                    return@withLock null
                }
                val now = System.currentTimeMillis()
                val authFingerprint = buildAuthFingerprint(auth)
                // token 能用 6 小时，页面准备的 TTL 只有 20 分钟，
                // 命中判断排在页面准备之后就等于让有效 token 也去付一次整页重载
                if (!forceRefresh) {
                    lookupCachedGvsPoToken(videoId, remoteHost, authFingerprint, session.identity, now)?.let { token ->
                        NPLogger.d(
                            TAG,
                            "GVS PO token cache hit without page prepare videoId=$videoId elapsedMs=${System.currentTimeMillis() - startedAtMs}"
                        )
                        return@withLock token
                    }
                }
                val pageSnapshot = ensurePreparedPage(
                    auth = auth,
                    authFingerprint = authFingerprint,
                    forceRefresh = forceRefresh,
                    maxAttempts = if (forceRefresh) {
                        FORCE_REFRESH_PAGE_PREPARE_ATTEMPTS
                    } else {
                        FOREGROUND_PAGE_PREPARE_ATTEMPTS
                    },
                    bootstrapUrls = resolveWebPoBootstrapUrls(backgroundWarmup = false)
                ) ?: return@withLock null
                if (requestGeneration != sessionGeneration) {
                    return@withLock null
                }
                if (!pageSnapshot.hasWebPoClient) {
                    NPLogger.w(TAG, "GVS PO token unavailable: page has no WebPoClient videoId=$videoId ytcfg=${pageSnapshot.hasYtcfg} elapsedMs=${System.currentTimeMillis() - startedAtMs}"); return@withLock null
                }

                val contentBinding = resolveYouTubeGvsContentBinding(
                    videoId = videoId,
                    bindsToVideoId = pageSnapshot.bindsGvsTokenToVideoId,
                    session = session
                ) ?: run { NPLogger.w(TAG, "GVS PO token unavailable: no content binding videoId=$videoId bindsToVideoId=${pageSnapshot.bindsGvsTokenToVideoId}"); return@withLock null }

                val cacheKey = buildCacheKey(
                    contentBinding = contentBinding,
                    remoteHost = remoteHost
                )
                if (!forceRefresh) {
                    synchronized(tokenCache) {
                        tokenCache[cacheKey]
                            ?.takeIf { it.expiresAtMs > now }
                            ?.let { cached ->
                                touchCacheKey(cacheKey, cached)
                                NPLogger.d(
                                    TAG,
                                    "GVS PO token cache hit videoId=$videoId ttlMs=${cached.expiresAtMs - now} elapsedMs=${System.currentTimeMillis() - startedAtMs}"
                                )
                                return@withLock cached.token
                            }
                    }
                }

                var rebuiltPageForMint = false
                repeat(MINT_ATTEMPTS) { attempt ->
                    if (requestGeneration != sessionGeneration) {
                        return@withLock null
                    }
                    val result = mintPoToken(contentBinding)
                    when {
                        result?.status == "ok" && result.token.isNotBlank() -> {
                            synchronized(tokenCache) {
                                tokenCache[cacheKey] = CachedWebPoToken(
                                    token = result.token,
                                    expiresAtMs = now + TOKEN_TTL_MS
                                )
                                cacheKeyIndex[
                                    buildCacheKeyIndexKey(videoId, remoteHost, authFingerprint, session.identity)
                                ] = cacheKey
                                // 只有页面明确说了不按 videoId 绑, 这份才能拿去给别的歌用
                                if (!pageSnapshot.bindsGvsTokenToVideoId) {
                                    sessionScopedCacheKeys[
                                        buildYouTubePoTokenSessionKey(remoteHost, authFingerprint, session.identity)
                                    ] = cacheKey
                                }
                                trimCacheLocked()
                            }
                            NPLogger.d(
                                TAG,
                                "GVS PO token minted videoId=$videoId elapsedMs=${System.currentTimeMillis() - startedAtMs}"
                            )
                            return@withLock result.token
                        }

                        result?.status == "backoff" -> {
                            delay(MINT_BACKOFF_MS.milliseconds)
                        }

                        result?.status == "missing" -> {
                            logUnavailable(
                                url = preparedUrl,
                                snapshot = pageSnapshot
                            )
                            return@withLock null
                        }

                        attempt < MINT_ATTEMPTS - 1 -> {
                            NPLogger.w(
                                TAG,
                                "WebPoClient mint failed (attempt=${attempt + 1}): videoId=$videoId status=${result?.status} error=${result?.error.orEmpty()}"
                            )
                            // 整页重建一次还铸不出来就不会因为多试几轮变好，
                            // 每次失败都重跑会让单次调用累积十几秒；
                            // 渲染进程退出后页面已释放（持锁期间只有释放会清空它），这次请求也不重建，留给下一次请求重新创建
                            if (rebuiltPageForMint || webView == null) {
                                return@withLock null
                            }
                            rebuiltPageForMint = true
                            ensurePreparedPage(
                                auth = auth,
                                authFingerprint = authFingerprint,
                                forceRefresh = true,
                                maxAttempts = FORCE_REFRESH_PAGE_PREPARE_ATTEMPTS,
                                bootstrapUrls = resolveWebPoBootstrapUrls(backgroundWarmup = false)
                            ) ?: return@withLock null
                        }

                        else -> {
                            NPLogger.w(
                                TAG,
                                "WebPoClient mint failed: ${result?.error.orEmpty()}"
                            )
                        }
                    }
                }

                null.also { NPLogger.w(TAG, "GVS PO token not minted after $MINT_ATTEMPTS attempts videoId=$videoId elapsedMs=${System.currentTimeMillis() - startedAtMs}") }
            } finally {
                setWebViewActive(active = false)
            }
        }
    }

    private suspend fun ensurePreparedPage(
        auth: YouTubeAuthBundle,
        authFingerprint: String,
        forceRefresh: Boolean,
        maxAttempts: Int,
        bootstrapUrls: List<String>
    ): WebPoPageSnapshot? {
        if (webSession.isForegroundLoginActive) {
            setWebViewActive(active = false)
            destroyPreparedWebViewAsync()
            return null
        }
        val shouldReload = forceRefresh ||
            webView == null ||
            preparedCookieFingerprint != authFingerprint ||
            System.currentTimeMillis() - preparedAtMs > WEBVIEW_RELOAD_TTL_MS
        if (!shouldReload) {
            if (!WebViewNetworkRoute.awaitCurrent(applicationContext)) return null
            setWebViewActive(active = true)
            return readPageSnapshot()
        }

        NPLogger.d(
            TAG,
            "WebPo page prepare: forceRefresh=$forceRefresh hasWebView=${webView != null} authChanged=${preparedCookieFingerprint != authFingerprint} urls=${bootstrapUrls.size}"
        )
        val activeWebView = ensureWebView() ?: return null
        setWebViewActive(active = true)
        syncCookies(activeWebView, auth)
        preparedCookieFingerprint = authFingerprint

        for (bootstrapUrl in bootstrapUrls) {
            var readyWithoutClientCount = 0
            val loaded = withContext(Dispatchers.Main) {
                // 渲染进程退出后实例已被销毁，这次准备直接放弃
                if (webView !== activeWebView) return@withContext false
                activeWebView.settings.userAgentString = auth.resolveBootstrapUserAgent()
                activeWebView.stopLoading()
                if (!WebViewNetworkRoute.awaitCurrent(activeWebView.context)) return@withContext false
                // 等路由时主线程可能已处理渲染进程退出，加载前再确认一次
                if (webView !== activeWebView) return@withContext false
                activeWebView.loadUrl(bootstrapUrl)
                true
            }
            if (!loaded) {
                NPLogger.w(TAG, "WebPo page not loaded: proxy route unavailable or WebView released, url=$bootstrapUrl")
                return null
            }

            val resolvedAttempts = maxAttempts.coerceAtLeast(1)
            for (attempt in 0 until resolvedAttempts) {
                delay(PAGE_PREPARE_BACKOFF_MS.milliseconds)
                if (webView !== activeWebView) return null
                val snapshot = readPageSnapshot() ?: continue
                if (snapshot.hasYtcfg && snapshot.hasWebPoClient) {
                    preparedAtMs = System.currentTimeMillis()
                    preparedUrl = bootstrapUrl
                    NPLogger.d(TAG, "WebPo page ready: url=$bootstrapUrl polls=${attempt + 1}")
                    return snapshot
                }
                val pageReady = snapshot.readyState.equals("interactive", ignoreCase = true) ||
                    snapshot.readyState.equals("complete", ignoreCase = true)
                if (pageReady && !snapshot.hasWebPoClient) {
                    readyWithoutClientCount += 1
                    if (readyWithoutClientCount >= PAGE_READY_UNAVAILABLE_THRESHOLD) {
                        logUnavailable(bootstrapUrl, snapshot)
                        break
                    }
                } else {
                    readyWithoutClientCount = 0
                }
                if (attempt == resolvedAttempts - 1) {
                    logUnavailable(bootstrapUrl, snapshot)
                }
            }
        }

        return readPageSnapshot()
    }

    private suspend fun ensureWebView(): WebView? = withContext(Dispatchers.Main) {
        webView ?: createPoTokenWebViewOrNull()?.also { created ->
            backgroundWebViewGuard = installYouTubeBackgroundWebViewGuard(created, TAG)
            webView = created
        }
    }

    /** 没有可用的 WebView 提供方或提供方正在更新时构造会抛出运行时异常，PO token 直接降级为无 */
    @SuppressLint("SetJavaScriptEnabled")
    private fun createPoTokenWebViewOrNull(): WebView? = try {
        WebView(applicationContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.loadsImagesAutomatically = false
            settings.mediaPlaybackRequiresUserGesture = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkImage = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = BootstrapWebViewClient()
            addJavascriptInterface(WebPoResultBridge(), JS_BRIDGE_NAME)
        }
    } catch (error: Exception) {
        NPLogger.w(TAG, "PO token WebView unavailable: ${error.message}", error)
        null
    }

    private suspend fun setWebViewActive(active: Boolean) = withContext(Dispatchers.Main) {
        val activeWebView = webView ?: return@withContext
        if (active) {
            activeWebView.onResume()
            activeWebView.resumeTimers()
        } else {
            activeWebView.onPause()
        }
    }

    private fun destroyPreparedWebViewAsync(rendererGone: Boolean = false) {
        val activeWebView = webView ?: return
        val activeGuard = backgroundWebViewGuard
        webView = null
        backgroundWebViewGuard = null
        val destroyBlock = {
            runCatching { removeYouTubeBackgroundWebViewGuard(activeGuard) }
            runCatching {
                // pauseTimers 会冻住整个进程里的 WebView，这里销毁前先把全局时钟恢复回来
                activeWebView.resumeTimers()
                // 渲染进程已退出的实例不能再加载页面，只能直接销毁
                if (!rendererGone) {
                    activeWebView.onPause()
                    activeWebView.stopLoading()
                }
                activeWebView.removeJavascriptInterface(JS_BRIDGE_NAME)
                activeWebView.webChromeClient = null
                activeWebView.webViewClient = WebViewClient()
                if (!rendererGone) {
                    activeWebView.loadUrl("about:blank")
                }
            }
            runCatching { activeWebView.destroy() }
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            destroyBlock()
        } else {
            // 这个 WebView 从不挂到窗口上，View.post 会一直留在 run queue 里不执行
            Handler(Looper.getMainLooper()).post(destroyBlock)
        }
        synchronized(pendingBridgeResults) {
            pendingBridgeResults.values.forEach { deferred ->
                deferred.complete("")
            }
            pendingBridgeResults.clear()
        }
        synchronized(pendingEvaluateResults) {
            pendingEvaluateResults.forEach { deferred ->
                deferred.complete(null)
            }
            pendingEvaluateResults.clear()
        }
    }

    private suspend fun syncCookies(
        activeWebView: WebView,
        auth: YouTubeAuthBundle
    ) = withContext(Dispatchers.Main) {
        val cookieManager = CookieManager.getInstance()
        val cookies = auth.normalized(savedAt = auth.savedAt).cookies
        webSession.applyAuthCookies(cookieManager, cookies)
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(activeWebView, true)
        cookieManager.flush()
    }

    private suspend fun readPageSnapshot(): WebPoPageSnapshot? {
        val raw = evaluateJavascript(
            """
                (() => {
                  const topWindow = window.top;
                  const ytcfg = topWindow?.ytcfg;
                  const getConfig = (key) => {
                    try {
                      if (ytcfg?.get) {
                        return ytcfg.get(key);
                      }
                      return ytcfg?.data_?.[key];
                    } catch (error) {
                      return null;
                    }
                  };
                  const findFactory = () => {
                    try {
                      const direct = topWindow?.['havuokmhhs-0']?.bevasrs?.wpc;
                      if (typeof direct === 'function') {
                        return direct;
                      }
                      for (const key of Object.getOwnPropertyNames(topWindow || {})) {
                        const candidate = topWindow?.[key]?.bevasrs?.wpc;
                        if (typeof candidate === 'function') {
                          return candidate;
                        }
                      }
                    } catch (error) {}
                    return null;
                  };
                  const webPlayerContexts = getConfig('WEB_PLAYER_CONTEXT_CONFIGS') || {};
                  const bindsToVideoId = Object.values(webPlayerContexts).some((context) => {
                    const flags = String(context?.serializedExperimentFlags || '');
                    return flags.includes('html5_generate_content_po_token=true');
                  });
                  return JSON.stringify({
                    readyState: document.readyState || '',
                    hasYtcfg: !!ytcfg,
                    hasWebPoClient: !!findFactory(),
                    bindsGvsTokenToVideoId: !!bindsToVideoId
                  });
                })()
            """.trimIndent()
        ) ?: return null

        return runCatching {
            val root = JSONObject(raw)
            WebPoPageSnapshot(
                readyState = root.optString("readyState"),
                hasYtcfg = root.optBoolean("hasYtcfg"),
                hasWebPoClient = root.optBoolean("hasWebPoClient"),
                bindsGvsTokenToVideoId = root.optBoolean("bindsGvsTokenToVideoId")
            )
        }.getOrNull()
    }

    private suspend fun mintPoToken(
        contentBinding: String
    ): WebPoMintResult? {
        val quotedBinding = JSONObject.quote(contentBinding)
        val raw = runAsyncJavascript(
            """
                const findFactory = () => {
                  const topWindow = window.top;
                  try {
                    const direct = topWindow?.['havuokmhhs-0']?.bevasrs?.wpc;
                    if (typeof direct === 'function') {
                      return direct;
                    }
                    for (const key of Object.getOwnPropertyNames(topWindow || {})) {
                      const candidate = topWindow?.[key]?.bevasrs?.wpc;
                      if (typeof candidate === 'function') {
                        return candidate;
                      }
                    }
                  } catch (error) {}
                  return null;
                };
                const factory = findFactory();
                if (!factory) {
                  __neriDone(JSON.stringify({ status: 'missing', error: 'WebPoClient unavailable' }));
                  return;
                }
                try {
                  const client = await factory();
                  const token = await client.mws({
                    c: $quotedBinding,
                    mc: false,
                    me: false
                  });
                  __neriDone(JSON.stringify({ status: 'ok', token: String(token || '') }));
                } catch (error) {
                  const message = String(error || '');
                  if (message.includes('SDF:notready')) {
                    __neriDone(JSON.stringify({ status: 'backoff', error: message }));
                    return;
                  }
                  __neriDone(JSON.stringify({ status: 'error', error: message }));
                }
            """.trimIndent()
        ) ?: return null

        return runCatching {
            val root = JSONObject(raw)
            WebPoMintResult(
                status = root.optString("status"),
                token = root.optString("token"),
                error = root.optString("error")
            )
        }.getOrNull()
    }

    private suspend fun evaluateJavascript(script: String): String? {
        val activeWebView = webView ?: return null
        val requestGeneration = sessionGeneration
        val result = CompletableDeferred<String?>()
        synchronized(pendingEvaluateResults) {
            pendingEvaluateResults.add(result)
        }
        return try {
            withContext(Dispatchers.Main) {
                if (requestGeneration != sessionGeneration || webView !== activeWebView) {
                    // 实例在登记之后才被释放时，清理逻辑已经结束，这里自己收尾
                    result.complete(null)
                    return@withContext
                }
                activeWebView.evaluateJavascript(script) { raw ->
                    result.complete(decodeEvaluateJavascriptValue(raw))
                }
            }
            withTimeoutOrNull(ASYNC_SCRIPT_TIMEOUT_MS.milliseconds) { result.await() }
        } finally {
            synchronized(pendingEvaluateResults) {
                pendingEvaluateResults.remove(result)
            }
        }
    }

    private suspend fun runAsyncJavascript(script: String): String? {
        val activeWebView = webView ?: return null
        val requestGeneration = sessionGeneration
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<String>()
        synchronized(pendingBridgeResults) {
            pendingBridgeResults[requestId] = deferred
        }

        return try {
            withContext(Dispatchers.Main) {
                if (requestGeneration != sessionGeneration || webView !== activeWebView) {
                    deferred.complete("")
                    return@withContext
                }
                activeWebView.evaluateJavascript(
                    """
                        (async () => {
                          const __neriDone = (payload) => {
                            try {
                              const encoded = btoa(unescape(encodeURIComponent(String(payload || ''))));
                              $JS_BRIDGE_NAME.postResult(${JSONObject.quote(requestId)}, encoded);
                            } catch (error) {
                              $JS_BRIDGE_NAME.postResult(${JSONObject.quote(requestId)}, '');
                            }
                          };
                          try {
                            $script
                          } catch (error) {
                            __neriDone(JSON.stringify({ status: 'error', error: String(error || '') }));
                          }
                        })();
                    """.trimIndent(),
                    null
                )
            }
            withTimeoutOrNull(ASYNC_SCRIPT_TIMEOUT_MS.milliseconds) { deferred.await() }
        } finally {
            synchronized(pendingBridgeResults) {
                pendingBridgeResults.remove(requestId)
            }
        }
    }

    private fun decodeEvaluateJavascriptValue(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isBlank() || value == "null") {
            return null
        }
        return runCatching {
            when (val parsed = JSONTokener(value).nextValue()) {
                is String -> parsed
                else -> parsed.toString()
            }
        }.getOrNull()
    }

    private fun buildAuthFingerprint(auth: YouTubeAuthBundle): String {
        return buildYouTubeWebPoAuthFingerprint(auth)
    }

    private fun logUnavailable(
        url: String,
        snapshot: WebPoPageSnapshot
    ) {
        val now = System.currentTimeMillis()
        if (now - lastUnavailableLogAtMs < UNAVAILABLE_LOG_INTERVAL_MS) {
            return
        }
        lastUnavailableLogAtMs = now
        NPLogger.d(
            TAG,
            "WebPoClient unavailable on $url, ready=${snapshot.readyState}, ytcfg=${snapshot.hasYtcfg}"
        )
    }

    /**
     * 不碰 WebView 的纯缓存查询
     *
     * 命中就直接给, 顺手把 videoId 索引指过去, 下一次连会话级那一跳都省了
     */
    private fun lookupCachedGvsPoToken(
        videoId: String,
        remoteHost: String,
        authFingerprint: String,
        sessionIdentity: String,
        nowMs: Long
    ): String? {
        val indexKey = buildCacheKeyIndexKey(videoId, remoteHost, authFingerprint, sessionIdentity)
        val sessionKey = buildYouTubePoTokenSessionKey(remoteHost, authFingerprint, sessionIdentity)
        return synchronized(tokenCache) {
            val cached = selectUsableYouTubePoToken(cacheKeyIndex[indexKey], tokenCache, nowMs)
                // 会话级 token 对所有歌都成立, 换歌不该再起一次 WebView
                ?: selectUsableYouTubePoToken(sessionScopedCacheKeys[sessionKey], tokenCache, nowMs)
                ?: return@synchronized null
            touchCacheKey(cached.first, cached.second)
            cacheKeyIndex[indexKey] = cached.first
            cached.second.token
        }
    }

    private fun buildCacheKey(
        contentBinding: String,
        remoteHost: String
    ): String {
        return "$contentBinding|$remoteHost"
    }

    private fun buildCacheKeyIndexKey(
        videoId: String,
        remoteHost: String,
        authFingerprint: String,
        sessionIdentity: String
    ): String {
        return "$videoId|$remoteHost|$authFingerprint|$sessionIdentity"
    }

    private fun touchCacheKey(
        cacheKey: String,
        entry: CachedWebPoToken
    ) {
        synchronized(tokenCache) {
            tokenCache.remove(cacheKey)
            tokenCache[cacheKey] = entry
        }
    }

    private fun trimCacheLocked() {
        while (tokenCache.size > TOKEN_CACHE_MAX_SIZE) {
            val eldestKey = tokenCache.entries.firstOrNull()?.key ?: break
            tokenCache.remove(eldestKey)
        }
        // 索引指向已淘汰的键只会白查一次并回落到正常路径，但不清理会无界增长
        cacheKeyIndex.entries.removeAll { it.value !in tokenCache }
        sessionScopedCacheKeys.entries.removeAll { it.value !in tokenCache }
    }

    private fun isAllowedBootstrapUri(uri: Uri?): Boolean {
        val resolvedUri = uri ?: return false
        if (resolvedUri.toString() == "about:blank") {
            return true
        }
        if (!resolvedUri.scheme.equals("https", ignoreCase = true)) {
            return false
        }
        return isTrustedYouTubeBootstrapHost(resolvedUri.host)
    }

    private inner class BootstrapWebViewClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val currentRequest = request ?: return false
            val uri = currentRequest.url
            if (!isAllowedMainFrameRequest(currentRequest) { isAllowedBootstrapUri(it) }) {
                NPLogger.w(TAG, "Blocked unexpected WebPo navigation: $uri")
                return true
            }
            return false
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
            interceptYouTubeSessionRotation(request) ?: super.shouldInterceptRequest(view, request)

        // 应用内的 WebView 共用渲染进程，这里返回 false 时渲染进程被回收或崩溃会连带结束整个应用
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            NPLogger.w(TAG, "WebPo renderer gone didCrash=${detail.didCrash()}, dropping prepared page")
            // 旧实例已在销毁队列里，只有当前实例需要在这里释放
            if (view === webView) {
                destroyPreparedWebViewAsync(rendererGone = true)
            }
            return true
        }
    }

    private inner class WebPoResultBridge {
        @Suppress("unused")
        @JavascriptInterface
        fun postResult(requestId: String, encodedPayload: String) {
            val payload = runCatching {
                if (encodedPayload.isBlank()) {
                    ""
                } else {
                    String(Base64.decode(encodedPayload, Base64.DEFAULT), Charsets.UTF_8)
                }
            }.getOrDefault("")

            synchronized(pendingBridgeResults) {
                pendingBridgeResults.remove(requestId)?.complete(payload)
            }
        }
    }
}
