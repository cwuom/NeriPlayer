package moe.ouom.neriplayer.platform.youtube.auth

import moe.ouom.neriplayer.platform.youtube.api.auth.hasLoginCookies

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import androidx.webkit.ScriptHandler
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.platform.youtube.api.auth.YouTubeAuthRefresher
import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthAutoRefreshResult
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthHealth
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthState
import moe.ouom.neriplayer.platform.youtube.api.auth.YouTubeCookieSupport
import moe.ouom.neriplayer.platform.youtube.api.auth.evaluateYouTubeAuthHealth
import moe.ouom.neriplayer.platform.youtube.api.transport.isTrustedYouTubeLoginHost
import moe.ouom.neriplayer.platform.youtube.api.web.installYouTubeBackgroundWebViewGuard
import moe.ouom.neriplayer.platform.youtube.api.web.interceptYouTubeSessionRotation
import moe.ouom.neriplayer.platform.youtube.api.web.removeYouTubeBackgroundWebViewGuard
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.weblogin.ForegroundWebLoginGuard
import moe.ouom.neriplayer.platform.youtube.auth.web.applyYouTubeWebCookies
import moe.ouom.neriplayer.platform.youtube.auth.web.collectYouTubeWebCookies
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeCookieRotationOutcome
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeCookieRotationState
import org.json.JSONObject
import org.json.JSONTokener

internal fun isYouTubeRefreshPageSettled(readyState: String): Boolean {
    return readyState.equals("interactive", ignoreCase = true) ||
        readyState.equals("complete", ignoreCase = true)
}

internal fun isTrustedYouTubeRefreshLoginUrl(candidate: String): Boolean {
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return false
    val scheme = uri.scheme ?: return false
    if (!scheme.equals("https", ignoreCase = true)) {
        return false
    }
    return isTrustedYouTubeLoginHost(uri.host)
}

internal fun resolveYouTubeRefreshLoginUrl(
    currentUrl: String,
    signInUrl: String,
    hasYtcfg: Boolean
): String {
    val normalizedSignInUrl = signInUrl.trim()
    if (normalizedSignInUrl.isNotBlank() && isTrustedYouTubeRefreshLoginUrl(normalizedSignInUrl)) {
        return normalizedSignInUrl
    }
    if (!hasYtcfg) {
        return ""
    }
    val continueUrl = currentUrl.trim().ifBlank { YOUTUBE_MUSIC_ORIGIN }
    return buildString {
        append("https://accounts.google.com/ServiceLogin?service=youtube&continue=")
        append(URLEncoder.encode(continueUrl, Charsets.UTF_8.name()))
    }
}

internal fun shouldTriggerYouTubeRefreshLogin(
    pageReady: Boolean,
    hasYtcfg: Boolean,
    hasLiveSessionSignal: Boolean,
    loginUrl: String,
    hasActiveSessionCookies: Boolean = false
): Boolean {
    // 手里还握着完整的登录 cookie 时不能因为页面没暴露会话信号就跳登录页，
    // 那一跳在用户看来就是登录态凭空没了
    if (hasActiveSessionCookies) {
        return false
    }
    return pageReady &&
        hasYtcfg &&
        !hasLiveSessionSignal &&
        loginUrl.isNotBlank() &&
        isTrustedYouTubeRefreshLoginUrl(loginUrl)
}

internal fun shouldAcceptYouTubeRefreshResult(
    pageReady: Boolean,
    hasYtcfg: Boolean,
    hasLiveSessionSignal: Boolean,
    recoveredActiveSession: Boolean
): Boolean {
    if (hasLiveSessionSignal) {
        return true
    }
    if (recoveredActiveSession) {
        return true
    }
    if (!pageReady || !hasYtcfg) {
        return false
    }
    // 页面和 ytcfg 都稳定了却还没确认登录，说明这份 cookie 快照大概率是游客态
    return false
}

/**
 * 快照被判成游客态时, 里面还有哪些身份 cookie 值得单独捞回来
 *
 * HSID 和 LOGIN_INFO 是 HttpOnly, 早期存档从没收录过, 而刷新一旦被判游客态就整份丢弃,
 * 存档于是永远补不齐这两项, 之后每次请求都是匿名, 匿名又会再触发一次刷新, 循环出不来;
 * 只挑存档里缺的那几项, 已有值不参与, 所以不存在把有效凭据换成陈旧值的风险
 */
internal fun collectSalvageableYouTubeIdentityCookies(
    persistedCookies: Map<String, String>,
    observedCookies: Map<String, String>
): Map<String, String> {
    if (!YouTubeCookieSupport.isLoggedIn(observedCookies)) {
        return emptyMap()
    }
    return observedCookies.filter { (key, value) ->
        value.isNotBlank() &&
            YouTubeCookieSupport.isIdentityCookieKey(key) &&
            persistedCookies[key].isNullOrBlank()
    }
}

internal fun resolveObservedYouTubeAuthUser(
    capturedAuthUser: String,
    pageSessionIndex: String
): String {
    return capturedAuthUser.trim().ifBlank { pageSessionIndex.trim() }
}

private fun createCookieRotationStateStore(
    context: Context
): YouTubeCookieRotationStateStore {
    return runCatching {
        SharedPreferencesYouTubeCookieRotationStateStore(context)
    }.onFailure { error ->
        // 纯 JVM 测试或受限进程没有可用 Context 时, 轮换仍可工作但不持久化节流状态
        NPLogger.w(
            "YouTubeAuthRefresh",
            "Cookie rotation state storage unavailable; using in-memory state.",
            error
        )
    }.getOrElse { InMemoryYouTubeCookieRotationStateStore() }
}

class YouTubeAuthAutoRefreshManager(
    context: Context,
    httpClientProvider: () -> okhttp3.OkHttpClient,
    private val authStore: YouTubeAuthStore,
    private val awaitWebViewRoute: suspend (Context) -> Boolean
) : YouTubeAuthRefresher {
    companion object {
        private const val TAG = "YouTubeAuthRefresh"
        private val REFRESH_URLS = listOf(
            YOUTUBE_MUSIC_ORIGIN,
            "https://www.youtube.com/?themeRefresh=1"
        )
        private val AUTH_HOSTS = setOf(
            "music.youtube.com",
            "www.youtube.com",
            "youtube.com",
            "m.youtube.com"
        )
        private const val PAGE_LOAD_TIMEOUT_MS = 12_000L
        private const val PAGE_SETTLE_DELAY_MS = 800L
        private const val REFRESH_COOLDOWN_MS = 15L * 60L * 1000L
        private const val FORCE_REFRESH_BACKOFF_MS = 90_000L
        private const val MAX_CONSECUTIVE_FAILURES = 2
        private const val CIRCUIT_BREAK_MS = 30L * 60L * 1000L
        private const val REASON_AUTH_VALID = "auth_valid"
    }

    private data class CapturedRequestHeaders(
        val cookieHeader: String = "",
        val authorization: String = "",
        val xGoogAuthUser: String = "",
        val origin: String = YOUTUBE_MUSIC_ORIGIN,
        val userAgent: String = ""
    )

    private data class RefreshPageSnapshot(
        val readyState: String = "",
        val hasYtcfg: Boolean = false,
        val loggedIn: Boolean = false,
        val sessionIndex: String = "",
        val delegatedSessionId: String = "",
        val userSessionId: String = "",
        val currentUrl: String = "",
        val signInUrl: String = ""
    ) {
        fun hasLiveSessionSignal(): Boolean {
            return loggedIn ||
                delegatedSessionId.isNotBlank() ||
                userSessionId.isNotBlank()
        }
    }

    private val applicationContext = context.applicationContext
    private val accessMutex = Mutex()
    private val refreshJobLock = Any()
    private val refreshJobs = mutableSetOf<Deferred<YouTubeAuthAutoRefreshResult>>()
    private val rotationState = createCookieRotationStateStore(applicationContext)
    private val cookieRotator = YouTubeCookieRotator(
        httpClientProvider = httpClientProvider,
        stateStore = rotationState
    )

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var backgroundWebViewGuard: ScriptHandler? = null

    @Volatile
    private var pendingPageLoad: CompletableDeferred<Boolean>? = null

    @Volatile
    private var capturedHeaders: CapturedRequestHeaders? = null

    @Volatile
    private var webViewUserAgent: String = ""

    @get:VisibleForTesting
    @set:VisibleForTesting
    internal var webViewForTest: WebView?
        get() = webView
        set(value) { webView = value }

    @get:VisibleForTesting
    @set:VisibleForTesting
    internal var pendingPageLoadForTest: CompletableDeferred<Boolean>?
        get() = pendingPageLoad
        set(value) { pendingPageLoad = value }

    @get:VisibleForTesting
    @set:VisibleForTesting
    internal var webViewUserAgentForTest: String
        get() = webViewUserAgent
        set(value) { webViewUserAgent = value }

    @Volatile
    private var lastAttemptAtMs: Long = 0L

    @Volatile
    private var consecutiveFailures: Int = 0

    @Volatile
    private var circuitOpenUntilMs: Long = 0L

    private class RefreshStoppedException : CancellationException("YouTube auth refresh stopped")

    suspend fun cancelAndAwaitRefresh() = withContext(NonCancellable) {
        val pending = synchronized(refreshJobLock) {
            refreshJobs.toList().also { jobs ->
                jobs.forEach { it.cancel(RefreshStoppedException()) }
            }
        }
        pending.joinAll()
    }

    suspend fun resetForAccountChange() {
        cancelAndAwaitRefresh()
        youtubeAuthRotationMutex.withLock {
            lastAttemptAtMs = 0L
            consecutiveFailures = 0
            circuitOpenUntilMs = 0L
            runCatching { rotationState.write(YouTubeCookieRotationState()) }
                .onFailure { NPLogger.w(TAG, "Failed to reset rotation status after an account change", it) }
        }
    }

    override suspend fun refreshIfNeeded(
        reason: String,
        force: Boolean
    ): YouTubeAuthAutoRefreshResult {
        if (!YouTubeFeatureGate.isEnabled()) {
            return YouTubeAuthAutoRefreshResult(reason = "youtube_disabled")
        }
        val requestedSnapshot = authStore.captureAuthSnapshot()
        val auth = requestedSnapshot.auth
        if (!auth.hasLoginCookies()) {
            return YouTubeAuthAutoRefreshResult(reason = "no_login_cookies")
        }
        if (ForegroundWebLoginGuard.isActive) {
            NPLogger.d(TAG, "refresh skipped reason=$reason gate=${ForegroundWebLoginGuard.SKIP_REASON}")
            return YouTubeAuthAutoRefreshResult(reason = ForegroundWebLoginGuard.SKIP_REASON)
        }
        return try {
            supervisorScope {
                val attempt = async(start = CoroutineStart.LAZY) {
                    refreshSavedAuth(reason, force, requestedSnapshot)
                }
                synchronized(refreshJobLock) {
                    refreshJobs += attempt
                    attempt.invokeOnCompletion {
                        synchronized(refreshJobLock) { refreshJobs -= attempt }
                    }
                    attempt.start()
                }
                try {
                    attempt.await()
                } catch (_: RefreshStoppedException) {
                    currentCoroutineContext().ensureActive()
                    YouTubeAuthAutoRefreshResult(attempted = true, reason = "refresh_cancelled")
                }
            }
        } catch (error: IOException) {
            NPLogger.w(TAG, "Failed to persist refreshed authentication; keeping the saved account", error)
            YouTubeAuthAutoRefreshResult(attempted = true, reason = "storage_unavailable")
        }
    }

    private suspend fun refreshSavedAuth(
        reason: String,
        force: Boolean,
        requestedSnapshot: YouTubeAuthSnapshot
    ): YouTubeAuthAutoRefreshResult {
        return accessMutex.withLock refresh@{
            if (ForegroundWebLoginGuard.isActive) {
                NPLogger.d(TAG, "refresh skipped reason=$reason gate=${ForegroundWebLoginGuard.SKIP_REASON}")
                return@refresh YouTubeAuthAutoRefreshResult(reason = ForegroundWebLoginGuard.SKIP_REASON)
            }
            if (!authStore.isCurrent(requestedSnapshot)) return@refresh staleAuthResult()
            var snapshot = requestedSnapshot
            val initialAuth = snapshot.auth
            val initialHealth = evaluateYouTubeAuthHealth(initialAuth)
            val now = System.currentTimeMillis()

            val gateDecision = shouldAttemptRefresh(
                auth = initialAuth,
                health = initialHealth,
                now = now,
                force = force
            )
            // 会话正常时也要按服务端给的周期轮换, 只等后台 6 小时一次的 Worker 会让 *PSIDTS 放旧;
            // 这种情况只做轻量轮换, 不起 WebView
            val rotateOnly = !gateDecision.allowed && gateDecision.reason == REASON_AUTH_VALID
            if (!gateDecision.allowed && !rotateOnly) {
                NPLogger.d(TAG, "refresh gated reason=$reason gate=${gateDecision.reason} force=$force state=${initialHealth.state}"); return@refresh YouTubeAuthAutoRefreshResult(reason = gateDecision.reason)
            }

            // *PSIDTS 十分钟就换一次, 先走一次轻量轮换, 成了就完全不必起 WebView
            val rotationOutcome = rotateSavedCookies(snapshot, force) ?: return@refresh staleAuthResult()
            if (rotationOutcome is YouTubeCookieRotationOutcome.Rotated) {
                val rotatedCookies = rotationOutcome.cookies
                NPLogger.i(
                    TAG,
                    "refresh rotated cookies reason=$reason keys=${rotatedCookies.keys.joinToString()} nextIntervalMs=${cookieRotator.nextRotationIntervalMs()}"
                )
                return@refresh YouTubeAuthAutoRefreshResult(
                    attempted = true,
                    refreshed = true,
                    authChanged = true,
                    reason = "rotated"
                )
            }
            if (rotateOnly) {
                return@refresh YouTubeAuthAutoRefreshResult(reason = gateDecision.reason)
            }

            lastAttemptAtMs = now
            NPLogger.d(
                TAG,
                "refresh attempt reason=$reason force=$force state=${initialHealth.state}"
            )

            try {
                val activeWebView = ensureWebView()
                    ?: return@refresh YouTubeAuthAutoRefreshResult(reason = "webview_unavailable")
                if (!syncCookies(activeWebView, snapshot)) return@refresh staleAuthResult()
                REFRESH_URLS.forEach { url ->
                    val currentAuth = snapshot.auth
                    val currentHealth = evaluateYouTubeAuthHealth(currentAuth)
                    if (!loadUrlAndAwait(activeWebView, url, snapshot)) {
                        return@forEach
                    }
                    delay(PAGE_SETTLE_DELAY_MS.milliseconds)
                    var pageSnapshot = readPageSnapshot(activeWebView)
                    var refreshedAuth = buildObservedAuthBundle(
                        base = currentAuth,
                        pageSnapshot = pageSnapshot
                    )
                    var refreshedHealth = evaluateYouTubeAuthHealth(
                        bundle = refreshedAuth,
                        now = System.currentTimeMillis()
                    )
                    NPLogger.d(
                        TAG,
                        "refresh observed reason=$reason url=$url cookies=${refreshedAuth.cookies.keys.joinToString()} activeKeys=${refreshedHealth.activeCookieKeys.joinToString()} pageReady=${pageSnapshot?.readyState.orEmpty()} liveSession=${pageSnapshot?.hasLiveSessionSignal() == true}"
                    )
                    val loginUrl = resolveYouTubeRefreshLoginUrl(
                        currentUrl = pageSnapshot?.currentUrl.orEmpty().ifBlank { url },
                        signInUrl = pageSnapshot?.signInUrl.orEmpty(),
                        hasYtcfg = pageSnapshot?.hasYtcfg == true
                    )
                    if (shouldTriggerYouTubeRefreshLogin(
                            pageReady = isYouTubeRefreshPageSettled(pageSnapshot?.readyState.orEmpty()),
                            hasYtcfg = pageSnapshot?.hasYtcfg == true,
                            hasLiveSessionSignal = pageSnapshot?.hasLiveSessionSignal() == true,
                            loginUrl = loginUrl,
                            hasActiveSessionCookies = YouTubeCookieSupport.isLoggedIn(refreshedAuth.cookies)
                        )
                    ) {
                        NPLogger.i(
                            TAG,
                            "refresh auto-login reason=$reason url=$url loginUrl=$loginUrl"
                        )
                        if (loadUrlAndAwait(activeWebView, loginUrl, snapshot)) {
                            delay(PAGE_SETTLE_DELAY_MS.milliseconds)
                            if (loadUrlAndAwait(activeWebView, url, snapshot)) {
                                delay(PAGE_SETTLE_DELAY_MS.milliseconds)
                            }
                            pageSnapshot = readPageSnapshot(activeWebView)
                            refreshedAuth = buildObservedAuthBundle(
                                base = currentAuth,
                                pageSnapshot = pageSnapshot
                            )
                            refreshedHealth = evaluateYouTubeAuthHealth(
                                bundle = refreshedAuth,
                                now = System.currentTimeMillis()
                            )
                            NPLogger.d(
                                TAG,
                                "refresh post-login reason=$reason url=$url cookies=${refreshedAuth.cookies.keys.joinToString()} activeKeys=${refreshedHealth.activeCookieKeys.joinToString()} pageReady=${pageSnapshot?.readyState.orEmpty()} liveSession=${pageSnapshot?.hasLiveSessionSignal() == true}"
                            )
                        }
                    }
                    if (
                        !YouTubeCookieSupport.isLoggedIn(refreshedAuth.cookies) ||
                        refreshedHealth.activeCookieKeys.isEmpty()
                    ) {
                        return@forEach
                    }

                    val authChanged = hasMeaningfulYouTubeAuthChange(currentAuth, refreshedAuth)
                    val recoveredActiveSession = currentHealth.activeCookieKeys.isEmpty() &&
                        refreshedHealth.activeCookieKeys.isNotEmpty()
                    val pageConfirmedSession = pageSnapshot?.hasLiveSessionSignal() == true
                    val pageReady = isYouTubeRefreshPageSettled(pageSnapshot?.readyState.orEmpty())
                    if (!shouldAcceptYouTubeRefreshResult(
                            pageReady = pageReady,
                            hasYtcfg = pageSnapshot?.hasYtcfg == true,
                            hasLiveSessionSignal = pageConfirmedSession,
                            recoveredActiveSession = recoveredActiveSession
                        )
                    ) {
                        NPLogger.w(
                            TAG,
                            "refresh skipped reason=$reason url=$url pageReady=${pageSnapshot?.readyState.orEmpty()} hasYtcfg=${pageSnapshot?.hasYtcfg == true} liveSession=$pageConfirmedSession"
                        )
                        // 整份结果不可信不代表这几项也不可信, 丢掉存档就再也补不回来了
                        val salvageableCookies = collectSalvageableYouTubeIdentityCookies(
                            persistedCookies = currentAuth.cookies,
                            observedCookies = refreshedAuth.cookies
                        )
                        if (salvageableCookies.isNotEmpty()) {
                            snapshot = authStore.updateAuthIfCurrent(snapshot) { current ->
                                mergeYouTubeAuthBundle(
                                    base = current,
                                    observedCookies = salvageableCookies
                                )
                            } ?: return@refresh staleAuthResult()
                            NPLogger.i(
                                TAG,
                                "refresh salvaged identity cookies reason=$reason url=$url keys=${salvageableCookies.keys.joinToString()}"
                            )
                        }
                        return@forEach
                    }

                    val shouldPersist = authChanged ||
                        currentHealth.state != refreshedHealth.state ||
                        currentHealth.state != YouTubeAuthState.Valid
                    if (shouldPersist) {
                        if (authStore.updateAuthIfCurrent(snapshot) { refreshedAuth } == null) {
                            return@refresh staleAuthResult()
                        }
                    } else if (!authStore.isCurrent(snapshot)) {
                        return@refresh staleAuthResult()
                    }
                    consecutiveFailures = 0
                    circuitOpenUntilMs = 0L
                    NPLogger.i(
                        TAG,
                        "refresh success reason=$reason url=$url authChanged=$authChanged persisted=$shouldPersist state=${refreshedHealth.state} liveSession=$pageConfirmedSession"
                    )
                    return@refresh YouTubeAuthAutoRefreshResult(
                        attempted = true,
                        refreshed = true,
                        authChanged = shouldPersist,
                        reason = "refreshed"
                    )
                }

                if (!authStore.isCurrent(snapshot)) return@refresh staleAuthResult()
                consecutiveFailures += 1
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    circuitOpenUntilMs = System.currentTimeMillis() + CIRCUIT_BREAK_MS
                }
                NPLogger.w(
                    TAG,
                    "refresh failed reason=$reason failures=$consecutiveFailures circuitUntil=$circuitOpenUntilMs"
                )
                YouTubeAuthAutoRefreshResult(
                    attempted = true,
                    refreshed = false,
                    reason = "refresh_failed"
                )
            } finally {
                releaseWebView()
            }
        }
    }

    /** 轮换成功时连同 WebView 一起写回; 存档在这期间被别处换掉时返回 null */
    private suspend fun rotateSavedCookies(
        snapshot: YouTubeAuthSnapshot,
        force: Boolean
    ): YouTubeCookieRotationOutcome? = youtubeAuthRotationMutex.withLock {
        if (!authStore.isCurrent(snapshot)) return@withLock null
        val outcome = cookieRotator.rotateDetailed(
            cookies = snapshot.auth.cookies,
            userAgent = snapshot.auth.userAgent.ifBlank { webViewUserAgent },
            force = force
        )
        if (outcome !is YouTubeCookieRotationOutcome.Rotated) return@withLock outcome
        val rotatedSnapshot = authStore.updateAuthIfCurrent(snapshot) { current ->
            mergeYouTubeAuthBundle(
                base = current,
                observedCookies = outcome.cookies,
                savedAt = System.currentTimeMillis()
            )
        } ?: return@withLock null
        outcome.takeIf { authStore.runIfCurrent(rotatedSnapshot) { syncRotatedCookiesToWebView(outcome.cookies) } }
    }

    private fun staleAuthResult() =
        YouTubeAuthAutoRefreshResult(attempted = true, reason = "auth_changed").also {
            NPLogger.d(TAG, "refresh dropped: saved account changed while refreshing")
        }

    private data class RefreshGateDecision(
        val allowed: Boolean,
        val reason: String
    )

    @VisibleForTesting
    internal fun shouldAttemptRefreshForTest(
        auth: YouTubeAuthBundle,
        health: YouTubeAuthHealth,
        now: Long,
        force: Boolean
    ): Pair<Boolean, String> = shouldAttemptRefresh(auth, health, now, force).let { it.allowed to it.reason }

    private fun shouldAttemptRefresh(
        auth: YouTubeAuthBundle,
        health: YouTubeAuthHealth,
        now: Long,
        force: Boolean
    ): RefreshGateDecision {
        if (!auth.hasLoginCookies()) {
            return RefreshGateDecision(allowed = false, reason = "no_login_cookies")
        }
        val hasActiveValidSession = health.state == YouTubeAuthState.Valid &&
            health.activeCookieKeys.isNotEmpty()
        if (!force && hasActiveValidSession) {
            return RefreshGateDecision(allowed = false, reason = REASON_AUTH_VALID)
        }
        if (health.state == YouTubeAuthState.Missing) {
            return RefreshGateDecision(allowed = false, reason = "auth_missing")
        }
        if (circuitOpenUntilMs > now) {
            return RefreshGateDecision(allowed = false, reason = "circuit_open")
        }
        val minIntervalMs = if (force) FORCE_REFRESH_BACKOFF_MS else REFRESH_COOLDOWN_MS
        if (lastAttemptAtMs > 0L && now - lastAttemptAtMs < minIntervalMs) {
            return RefreshGateDecision(allowed = false, reason = "cooldown")
        }
        return RefreshGateDecision(allowed = true, reason = "allowed")
    }

    private suspend fun ensureWebView(): WebView? = withContext(Dispatchers.Main) {
        webView ?: createRefreshWebViewOrNull()?.also { created ->
            backgroundWebViewGuard = installYouTubeBackgroundWebViewGuard(created, TAG)
            webViewUserAgent = created.settings.userAgentString.orEmpty()
        }
    }

    /** 没有可用的 WebView 提供方或提供方正在更新时构造会抛出运行时异常，刷新直接降级 */
    @SuppressLint("SetJavaScriptEnabled")
    private fun createRefreshWebViewOrNull(): WebView? = try {
        val created = WebView(applicationContext)
        webView = created
        created.apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = false
            settings.mediaPlaybackRequiresUserGesture = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = RefreshWebViewClient()
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "refresh WebView unavailable: ${error.message}", error)
        null
    }

    private suspend fun releaseWebView() = withContext(NonCancellable + Dispatchers.Main) {
        releaseWebViewOnMain(rendererGone = false)
    }

    private fun releaseWebViewOnMain(rendererGone: Boolean) {
        pendingPageLoad?.complete(false)
        pendingPageLoad = null
        val activeWebView = webView
        val guard = backgroundWebViewGuard
        backgroundWebViewGuard = null
        webView = null
        capturedHeaders = null
        webViewUserAgent = ""
        runCatching { removeYouTubeBackgroundWebViewGuard(guard) }
            .onFailure { NPLogger.w(TAG, "Failed to remove refresh WebView guard", it) }
        if (activeWebView == null) return
        // 渲染进程已退出的实例不能再操作页面，只能直接销毁
        if (!rendererGone) {
            runCatching { activeWebView.stopLoading() }
                .onFailure { NPLogger.w(TAG, "Failed to stop refresh WebView", it) }
        }
        runCatching {
            activeWebView.webChromeClient = null
            activeWebView.webViewClient = WebViewClient()
        }.onFailure { NPLogger.w(TAG, "Failed to detach refresh WebView clients", it) }
        runCatching { activeWebView.destroy() }
            .onFailure { NPLogger.w(TAG, "Failed to destroy refresh WebView", it) }
    }

    @VisibleForTesting
    internal suspend fun releaseWebViewForTest() {
        releaseWebView()
    }

    @VisibleForTesting
    internal suspend fun ensureWebViewForTest(): WebView? = ensureWebView()

    private suspend fun syncCookies(
        activeWebView: WebView,
        snapshot: YouTubeAuthSnapshot
    ) = withContext(Dispatchers.Main) {
        authStore.runIfCurrent(snapshot) {
            val cookieManager = CookieManager.getInstance()
            val normalizedAuth = snapshot.auth
            NPLogger.d(
                TAG,
                "refresh seed cookies keys=${normalizedAuth.cookies.keys.joinToString()}"
            )
            applyYouTubeWebCookies(
                cookieManager = cookieManager,
                cookies = normalizedAuth.cookies,
                urls = YouTubeCookieSupport.webCookieReadUrls,
                skipExisting = false,
                replaceExisting = true,
                includeConsentCookie = true
            )
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(activeWebView, true)
            cookieManager.flush()
        }
    }

    private suspend fun loadUrlAndAwait(
        activeWebView: WebView,
        url: String,
        snapshot: YouTubeAuthSnapshot
    ): Boolean {
        if (ForegroundWebLoginGuard.isActive) {
            return false
        }
        val deferred = CompletableDeferred<Boolean>()
        val started = withContext(Dispatchers.Main) {
            // 渲染进程退出后实例已被销毁，后续页面都不再加载
            if (webView !== activeWebView) return@withContext false
            activeWebView.stopLoading()
            if (!awaitWebViewRoute(applicationContext) || ForegroundWebLoginGuard.isActive) return@withContext false
            // 等路由时主线程可能已处理渲染进程退出，登记等待前再确认一次
            if (webView !== activeWebView) return@withContext false
            authStore.runIfCurrent(snapshot) {
                capturedHeaders = null
                pendingPageLoad = deferred
                activeWebView.loadUrl(url)
            }
        }
        if (!started) {
            NPLogger.d(TAG, "refresh page not started: url=$url, proxy route unavailable, WebView released or account changed")
            pendingPageLoad = null
            return false
        }
        val loaded = withTimeoutOrNull(PAGE_LOAD_TIMEOUT_MS.milliseconds) {
            deferred.await()
        }
        if (loaded != true) NPLogger.w(TAG, "refresh page not loaded: url=$url, timedOut=${loaded == null}")
        return loaded ?: false
    }

    private suspend fun readPageSnapshot(
        activeWebView: WebView
    ): RefreshPageSnapshot? {
        val raw = evaluateJavascript(
            activeWebView = activeWebView,
            script = """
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
                  return JSON.stringify({
                    readyState: document.readyState || '',
                    hasYtcfg: !!ytcfg,
                    loggedIn: !!getConfig('LOGGED_IN'),
                    sessionIndex: String(getConfig('SESSION_INDEX') || ''),
                    delegatedSessionId: String(getConfig('DELEGATED_SESSION_ID') || ''),
                    userSessionId: String(getConfig('USER_SESSION_ID') || ''),
                    currentUrl: String(topWindow?.location?.href || location.href || ''),
                    signInUrl: (() => {
                      const raw = String(
                        getConfig('SIGNIN_URL')
                          || topWindow?.document?.querySelector('a[href*="accounts.google.com"]')?.href
                          || topWindow?.document?.querySelector('a[href*="ServiceLogin"]')?.href
                          || ''
                      );
                      if (!raw) {
                        return '';
                      }
                      try {
                        return String(new URL(raw, topWindow?.location?.href || location.href).toString());
                      } catch (error) {
                        return raw;
                      }
                    })()
                  });
                })()
            """.trimIndent()
        ) ?: return null

        return runCatching {
            val root = JSONObject(raw)
            RefreshPageSnapshot(
                readyState = root.optString("readyState"),
                hasYtcfg = root.optBoolean("hasYtcfg"),
                loggedIn = root.optBoolean("loggedIn"),
                sessionIndex = root.optString("sessionIndex"),
                delegatedSessionId = root.optString("delegatedSessionId"),
                userSessionId = root.optString("userSessionId"),
                currentUrl = root.optString("currentUrl"),
                signInUrl = root.optString("signInUrl")
            )
        }.getOrNull()
    }

    /**
     * 轮换出来的新值也要写回浏览器
     *
     * 存档和 WebView 各存一份, 只更新存档的话下次页面加载还是拿旧值去请求
     */
    private fun syncRotatedCookiesToWebView(rotatedCookies: Map<String, String>) {
        runCatching {
            applyYouTubeWebCookies(
                cookieManager = CookieManager.getInstance(),
                cookies = rotatedCookies,
                urls = YouTubeCookieSupport.webCookieReadUrls,
                skipExisting = false
            )
        }.onFailure { error ->
            NPLogger.w(TAG, "sync rotated cookies to webview failed: ${error.message}")
        }
    }

    private fun buildObservedAuthBundle(
        base: YouTubeAuthBundle,
        pageSnapshot: RefreshPageSnapshot?
    ): YouTubeAuthBundle {
        CookieManager.getInstance().flush()
        val headers = capturedHeaders
        val observedCookies = collectObservedYouTubeAuthCookies(
            snapshotCookies = collectYouTubeWebCookies(CookieManager.getInstance()),
            requestCookieHeader = headers?.cookieHeader.orEmpty()
        )
        NPLogger.d(
            TAG,
            "refresh observed cookies keys=${observedCookies.keys.joinToString()}"
        )
        val merged = mergeYouTubeAuthBundle(
            base = base,
            observedCookies = observedCookies,
            observedCookiesAreSnapshot = true,
            authorization = headers?.authorization.orEmpty(),
            // 隐藏刷新页不一定会主动发 youtubei 请求，这里回退到页面公开的 SESSION_INDEX
            xGoogAuthUser = resolveObservedYouTubeAuthUser(
                capturedAuthUser = headers?.xGoogAuthUser.orEmpty(),
                pageSessionIndex = pageSnapshot?.sessionIndex.orEmpty()
            ),
            origin = headers?.origin.orEmpty().ifBlank { YOUTUBE_MUSIC_ORIGIN },
            userAgent = headers?.userAgent.orEmpty().ifBlank { webViewUserAgent },
            savedAt = System.currentTimeMillis()
        )
        return preserveMatchingYouTubeAuthCookies(
            previous = base,
            current = merged
        )
    }

    private fun captureAuthHeaders(request: WebResourceRequest?): Boolean {
        val currentRequest = request ?: return false
        val host = currentRequest.url.host?.lowercase() ?: return false
        if (host !in AUTH_HOSTS) {
            return false
        }

        val headers = currentRequest.requestHeaders
        val authorization = findHeader(headers, "Authorization")
        val cookieHeader = findHeader(headers, "Cookie")
        val xGoogAuthUser = findHeader(headers, "X-Goog-AuthUser")
        val origin = findHeader(headers, "X-Origin")
            .ifBlank { findHeader(headers, "Origin") }
            .ifBlank { YOUTUBE_MUSIC_ORIGIN }
        val userAgent = findHeader(headers, "User-Agent")
            .ifBlank { webViewUserAgent }

        val path = currentRequest.url.encodedPath.orEmpty()
        val hasUsefulCookie = YouTubeCookieSupport.hasUsefulRequestCookies(cookieHeader)
        val isYouTubeiRequest = path.startsWith("/youtubei/v1/")
        if (!isYouTubeiRequest && authorization.isBlank() && !hasUsefulCookie) {
            return false
        }

        capturedHeaders = CapturedRequestHeaders(
            cookieHeader = cookieHeader,
            authorization = authorization,
            xGoogAuthUser = xGoogAuthUser,
            origin = origin,
            userAgent = userAgent
        )
        return true
    }

    private fun findHeader(headers: Map<String, String>, name: String): String {
        return headers.entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }
            ?.value
            .orEmpty()
    }

    private suspend fun evaluateJavascript(
        activeWebView: WebView,
        script: String
    ): String? = withContext(Dispatchers.Main) {
        if (webView !== activeWebView) return@withContext null
        val result = CompletableDeferred<String?>()
        activeWebView.evaluateJavascript(script) { raw ->
            result.complete(decodeEvaluateJavascriptValue(raw))
        }
        withTimeoutOrNull(PAGE_LOAD_TIMEOUT_MS.milliseconds) {
            result.await()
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

    private inner class RefreshWebViewClient : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            interceptYouTubeSessionRotation(request)?.let { return it }
            return super.shouldInterceptRequest(view, request).also {
                if (view === webView) captureAuthHeaders(request)
            }
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (view === webView) {
                CookieManager.getInstance().flush()
                pendingPageLoad?.complete(true)
                pendingPageLoad = null
            }
            super.onPageFinished(view, url)
        }

        // 应用内的 WebView 共用渲染进程，这里返回 false 时渲染进程被回收或崩溃会连带结束整个应用
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            NPLogger.w(TAG, "refresh WebView renderer gone didCrash=${detail.didCrash()}")
            if (view === webView) {
                releaseWebViewOnMain(rendererGone = true)
            }
            return true
        }
    }
}
