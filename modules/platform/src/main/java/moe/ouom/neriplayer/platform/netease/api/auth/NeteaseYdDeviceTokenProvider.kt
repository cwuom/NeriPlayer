package moe.ouom.neriplayer.platform.netease.api.auth

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.weblogin.WebViewNetworkRoute
import org.json.JSONObject
import kotlin.time.Duration.Companion.milliseconds

private const val NETEASE_YD_TOKEN_TAG = "NERI-NeteaseYdToken"
private const val NETEASE_YD_TOKEN_URL = "https://music.163.com/"
private const val NETEASE_YD_TOKEN_APP_ID = "9d0ef7e0905d422cba1ecf7e73d77e67"
private const val NETEASE_YD_TOKEN_BRIDGE = "__NERI_NETEASE_YD_BRIDGE__"
private const val NETEASE_YD_TOKEN_UA =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/149.0.0.0 Safari/537.36 Edg/149.0.0.0"
private const val NETEASE_YD_PAGE_TIMEOUT_MS = 15_000L
private const val NETEASE_YD_READY_TIMEOUT_MS = 12_000L
private const val NETEASE_YD_TOKEN_TIMEOUT_MS = 12_000L
private const val NETEASE_YD_READY_POLL_MS = 400L

class NeteaseYdDeviceTokenProvider internal constructor(
    private val context: Context,
    private val webViewFactory: (Context) -> WebView
) {

    constructor(context: Context) : this(context, { WebView(it) })

    suspend fun getCommentToken(): String = getSnapshot(watchmanBusinessId = COMMENT_WATCHMAN_BUSINESS_ID).token

    /** 网页手机号登录提交的 checkToken，与评论同一个易盾产品、不同业务 ID */
    internal suspend fun getLoginSnapshot(): NeteaseYdDeviceSnapshot =
        getSnapshot(watchmanBusinessId = LOGIN_WATCHMAN_BUSINESS_ID)

    internal suspend fun getSnapshot(watchmanBusinessId: String? = null): NeteaseYdDeviceSnapshot {
        NPLogger.d(NETEASE_YD_TOKEN_TAG, "getToken start")
        val page = TokenPage()
        return try {
            if (!openTokenPage(page)) {
                return NeteaseYdDeviceSnapshot()
            }
            val pageReady = waitPageReady(page)
            if (!pageReady) {
                NPLogger.w(NETEASE_YD_TOKEN_TAG, "getToken aborted because page did not finish loading")
                return NeteaseYdDeviceSnapshot()
            }

            val apiReady = waitFingerprintApiReady(page, useWatchman = watchmanBusinessId != null)
            if (!apiReady) {
                NPLogger.w(
                    NETEASE_YD_TOKEN_TAG,
                    "getToken aborted because createNEFingerprint is unavailable rendererGone=${page.rendererGone}"
                )
                return NeteaseYdDeviceSnapshot(cookies = readCookieMap())
            }

            requestToken(page, watchmanBusinessId)
            val snapshot = withTimeoutOrNull(NETEASE_YD_TOKEN_TIMEOUT_MS.milliseconds) {
                page.tokenResult.await()
            } ?: NeteaseYdDeviceSnapshot(cookies = readCookieMap())
            NPLogger.d(
                NETEASE_YD_TOKEN_TAG,
                "getToken finished tokenLength=${snapshot.token.length} sDeviceIdLength=${snapshot.sDeviceId.length} cookieKeys=${snapshot.cookies.keys}"
            )
            snapshot
        } finally {
            withContext(NonCancellable) { destroyWebView(page) }
        }
    }

    private suspend fun openTokenPage(page: TokenPage): Boolean = withContext(Dispatchers.Main) {
        // 没有可用的 WebView 提供方或提供方正在更新时构造会抛出运行时异常，令牌直接降级为空
        try {
            // 旧版 WebView 装不了代理时仍照原来的方式加载，令牌拿不到只会让登录更容易被风控
            WebViewNetworkRoute.awaitCurrent(context)
            page.webView = buildTokenWebView(page)
            true
        } catch (error: RuntimeException) {
            NPLogger.w(NETEASE_YD_TOKEN_TAG, "getToken skipped because WebView is unavailable: ${error.message}")
            false
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun buildTokenWebView(page: TokenPage): WebView {
        return webViewFactory(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = NETEASE_YD_TOKEN_UA
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    NPLogger.d(NETEASE_YD_TOKEN_TAG, "pageFinished url=$url")
                    page.loaded.complete(Unit)
                }

                // 应用内的 WebView 共用渲染进程，这里返回 false 时渲染进程被回收或崩溃会连带结束整个应用
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    NPLogger.w(NETEASE_YD_TOKEN_TAG, "renderer gone didCrash=${detail.didCrash()}, dropping token page")
                    page.markRendererGone()
                    releaseWebView(page)
                    return true
                }
            }
            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onToken(raw: String?) {
                        val payload = raw.orEmpty()
                        runCatching {
                            val json = JSONObject(payload)
                            val token = json.optString("token")
                            val error = json.optString("error")
                            val cookieMap = readCookieMap()
                            val sDeviceId = cookieMap["sDeviceId"].orEmpty()
                            NPLogger.d(
                                NETEASE_YD_TOKEN_TAG,
                                "bridge onToken tokenLength=${token.length} error=${error.ifBlank { "<none>" }} " +
                                    "sDeviceIdLength=${sDeviceId.length} cookieKeys=${cookieMap.keys}"
                            )
                            page.tokenResult.complete(
                                NeteaseYdDeviceSnapshot(
                                    token = token.takeIf { it.isNotBlank() }.orEmpty(),
                                    sDeviceId = sDeviceId,
                                    cookies = cookieMap
                                )
                            )
                        }.onFailure {
                            NPLogger.w(NETEASE_YD_TOKEN_TAG, "bridge parse failed")
                            page.tokenResult.complete(NeteaseYdDeviceSnapshot(cookies = readCookieMap()))
                        }
                    }
                },
                NETEASE_YD_TOKEN_BRIDGE
            )
            loadUrl(NETEASE_YD_TOKEN_URL)
        }
    }

    private suspend fun waitPageReady(page: TokenPage): Boolean {
        val loaded = withTimeoutOrNull(NETEASE_YD_PAGE_TIMEOUT_MS.milliseconds) {
            page.loaded.await()
        } != null && !page.rendererGone
        val cookieMap = readCookieMap()
        val sDeviceIdLength = cookieMap["sDeviceId"]?.length ?: 0
        NPLogger.d(
            NETEASE_YD_TOKEN_TAG,
            "waitPageReady loaded=$loaded currentUrl=${withContext(Dispatchers.Main) { page.webView?.url.orEmpty() }}"
        )
        NPLogger.d(
            NETEASE_YD_TOKEN_TAG,
            "waitPageReady cookieKeys=${cookieMap.keys} sDeviceIdLength=$sDeviceIdLength"
        )
        return loaded
    }

    private suspend fun waitFingerprintApiReady(page: TokenPage, useWatchman: Boolean): Boolean {
        val deadline = System.currentTimeMillis() + NETEASE_YD_READY_TIMEOUT_MS
        var attempt = 0
        while (System.currentTimeMillis() < deadline) {
            attempt += 1
            val script = if (useWatchman) WATCHMAN_READY_SCRIPT else READY_CHECK_SCRIPT
            val ready = evaluateJson(page, script)?.optBoolean("ready") == true
            NPLogger.d(NETEASE_YD_TOKEN_TAG, "waitFingerprintApiReady attempt=$attempt ready=$ready")
            if (ready) {
                return true
            }
            // 渲染进程退出后脚本不会再有结果，继续轮询只会白等到超时
            if (page.rendererGone) {
                return false
            }
            delay(NETEASE_YD_READY_POLL_MS.milliseconds)
        }
        return false
    }

    private suspend fun requestToken(page: TokenPage, watchmanBusinessId: String?) {
        NPLogger.d(NETEASE_YD_TOKEN_TAG, "requestToken start")
        val script = watchmanBusinessId?.let { buildWatchmanTokenScript(it) } ?: buildRequestTokenScript()
        evaluateRaw(page, script)
    }

    private fun readCookieMap(): Map<String, String> {
        val raw = CookieManager.getInstance().getCookie(NETEASE_YD_TOKEN_URL).orEmpty()
        if (raw.isBlank()) {
            return emptyMap()
        }
        val result = linkedMapOf<String, String>()
        raw.split(';')
            .map(String::trim)
            .filter { it.isNotBlank() && it.contains('=') }
            .forEach { pair ->
                val index = pair.indexOf('=')
                if (index > 0) {
                    result[pair.substring(0, index)] = pair.substring(index + 1)
                }
            }
        return result
    }

    private suspend fun evaluateJson(page: TokenPage, script: String): JSONObject? {
        val raw = evaluateRaw(page, script) ?: return null
        val normalized = raw.decodeJsStringLiteral()
        return runCatching { JSONObject(normalized) }
            .onFailure { error ->
                NPLogger.w(NETEASE_YD_TOKEN_TAG, "evaluateJson failed raw=${normalized.take(160)}", error)
            }
            .getOrNull()
    }

    private suspend fun evaluateRaw(page: TokenPage, script: String): String? {
        return withContext(Dispatchers.Main) {
            val webView = page.webView ?: return@withContext null
            val deferred = CompletableDeferred<String?>()
            // 渲染进程退出后回调永远不会到来，登记后由 markRendererGone 放行
            page.pendingEvaluation = deferred
            webView.evaluateJavascript(script, ValueCallback { value ->
                deferred.complete(value)
            })
            deferred.await()
        }
    }

    private suspend fun destroyWebView(page: TokenPage) = withContext(Dispatchers.Main) {
        releaseWebView(page)
    }

    private fun releaseWebView(page: TokenPage) {
        val webView = page.webView ?: return
        page.webView = null
        runCatching {
            webView.removeJavascriptInterface(NETEASE_YD_TOKEN_BRIDGE)
            // 渲染进程已退出的实例不能再加载页面，只能直接销毁
            if (!page.rendererGone) {
                webView.stopLoading()
            }
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            if (!page.rendererGone) {
                webView.loadUrl("about:blank")
            }
        }.onFailure { error ->
            NPLogger.w(NETEASE_YD_TOKEN_TAG, "releaseWebView failed", error)
        }
        runCatching { webView.destroy() }.onFailure { error ->
            NPLogger.w(NETEASE_YD_TOKEN_TAG, "destroyWebView failed", error)
        }
    }

    private fun buildRequestTokenScript(): String {
        return """
            (function() {
              try {
                if (typeof createNEFingerprint !== 'function') {
                  window.$NETEASE_YD_TOKEN_BRIDGE.onToken(JSON.stringify({error: 'createNEFingerprint missing'}));
                  return 'missing';
                }
                var instance = createNEFingerprint({appId: '$NETEASE_YD_TOKEN_APP_ID', timeout: 6000});
                instance.getToken().then(function(result) {
                  window.$NETEASE_YD_TOKEN_BRIDGE.onToken(JSON.stringify({
                    token: (result && result.token) || '',
                    keys: result ? Object.keys(result) : []
                  }));
                }).catch(function(error) {
                  window.$NETEASE_YD_TOKEN_BRIDGE.onToken(JSON.stringify({error: String(error)}));
                });
                return 'started';
              } catch (error) {
                window.$NETEASE_YD_TOKEN_BRIDGE.onToken(JSON.stringify({error: String(error)}));
                return 'error';
              }
            })();
        """.trimIndent()
    }

    private fun String.decodeJsStringLiteral(): String {
        val trimmed = trim()
        if (trimmed == "null" || trimmed.isEmpty()) {
            return ""
        }
        if (trimmed.firstOrNull() != '"' || trimmed.lastOrNull() != '"') {
            return trimmed
        }
        return runCatching { JSONObject("{\"v\":$trimmed}").optString("v") }.getOrDefault(trimmed)
    }

    /** 单次取令牌用到的页面；渲染进程退出后放行所有等待点，调用方立即降级而不是挂到超时或一直挂起 */
    private class TokenPage {
        val loaded = CompletableDeferred<Unit>()
        val tokenResult = CompletableDeferred<NeteaseYdDeviceSnapshot?>()

        @Volatile
        var rendererGone = false
            private set

        // 以下两个字段只在主线程读写
        var webView: WebView? = null
        var pendingEvaluation: CompletableDeferred<String?>? = null

        fun markRendererGone() {
            rendererGone = true
            loaded.complete(Unit)
            tokenResult.complete(null)
            pendingEvaluation?.complete(null)
        }
    }

    private companion object {
        // 评论校验与二维码登录使用不同业务令牌，沿用网页的 watchman 获取方式
        private const val COMMENT_WATCHMAN_BUSINESS_ID = "bd5d2f973ef74cd2a61325a412ae54d9"
        private const val LOGIN_WATCHMAN_BUSINESS_ID = "0b0cdd23ed1144a0b78de049edc09824"

        private val WATCHMAN_READY_SCRIPT = """
            (function() {
              if (window.WM && typeof window.WM.getToken === 'function') {
                return JSON.stringify({ready: true});
              }
              if (!window.__neriCommentWatchmanLoading) {
                window.__neriCommentWatchmanLoading = true;
                var script = document.createElement('script');
                script.src = 'https://acstatic-dun.126.net/tool.min.js';
                script.onload = function() {
                  initWatchman({productNumber: 'YD00000558929251', onload: function(instance) {
                    window.WM = instance;
                  }});
                };
                document.head.appendChild(script);
              }
              return JSON.stringify({ready: false});
            })();
        """.trimIndent()

        private fun buildWatchmanTokenScript(businessId: String): String = """
            (function() {
              try {
                window.WM.getToken('$businessId', function(token) {
                  window.$NETEASE_YD_TOKEN_BRIDGE.onToken(JSON.stringify({token: token || ''}));
                });
              } catch (error) {
                window.$NETEASE_YD_TOKEN_BRIDGE.onToken(JSON.stringify({error: 'watchman token unavailable'}));
              }
            })();
        """.trimIndent()

        private val READY_CHECK_SCRIPT = """
            (function() {
              try {
                return JSON.stringify({
                  ready: typeof createNEFingerprint === 'function',
                  href: location.href
                });
              } catch (error) {
                return JSON.stringify({
                  ready: false,
                  error: String(error)
                });
              }
            })();
        """.trimIndent()
    }
}
