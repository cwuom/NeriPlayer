package moe.ouom.neriplayer.platform.netease.api.auth

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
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

class NeteaseYdDeviceTokenProvider(
    private val context: Context
) {

    suspend fun getCommentToken(): String = getSnapshot(watchmanBusinessId = COMMENT_WATCHMAN_BUSINESS_ID).token

    /** 网页手机号登录提交的 checkToken，与评论同一个易盾产品、不同业务 ID */
    internal suspend fun getLoginSnapshot(): NeteaseYdDeviceSnapshot =
        getSnapshot(watchmanBusinessId = LOGIN_WATCHMAN_BUSINESS_ID)

    internal suspend fun getSnapshot(watchmanBusinessId: String? = null): NeteaseYdDeviceSnapshot {
        NPLogger.d(NETEASE_YD_TOKEN_TAG, "getToken start")
        val pageLoaded = CompletableDeferred<Unit>()
        val tokenResult = CompletableDeferred<NeteaseYdDeviceSnapshot>()
        val webView = createWebView(pageLoaded, tokenResult) ?: return NeteaseYdDeviceSnapshot()

        return try {
            val pageReady = waitPageReady(webView, pageLoaded)
            if (!pageReady) {
                NPLogger.w(NETEASE_YD_TOKEN_TAG, "getToken aborted because page did not finish loading")
                return NeteaseYdDeviceSnapshot()
            }

            val apiReady = waitFingerprintApiReady(webView, useWatchman = watchmanBusinessId != null)
            if (!apiReady) {
                NPLogger.w(NETEASE_YD_TOKEN_TAG, "getToken aborted because createNEFingerprint is unavailable")
                return NeteaseYdDeviceSnapshot(cookies = readCookieMap())
            }

            requestToken(webView, watchmanBusinessId)
            val snapshot = withTimeoutOrNull(NETEASE_YD_TOKEN_TIMEOUT_MS.milliseconds) {
                tokenResult.await()
            } ?: NeteaseYdDeviceSnapshot(cookies = readCookieMap())
            NPLogger.d(
                NETEASE_YD_TOKEN_TAG,
                "getToken finished tokenLength=${snapshot.token.length} sDeviceIdLength=${snapshot.sDeviceId.length} cookieKeys=${snapshot.cookies.keys}"
            )
            snapshot
        } finally {
            withContext(NonCancellable) { destroyWebView(webView) }
        }
    }

    private suspend fun createWebView(
        pageLoaded: CompletableDeferred<Unit>,
        tokenResult: CompletableDeferred<NeteaseYdDeviceSnapshot>
    ): WebView? = withContext(Dispatchers.Main) {
        // 没有可用的 WebView 提供方或提供方正在更新时构造会抛出运行时异常，令牌直接降级为空
        try {
            buildTokenWebView(pageLoaded, tokenResult)
        } catch (error: RuntimeException) {
            NPLogger.w(NETEASE_YD_TOKEN_TAG, "getToken skipped because WebView is unavailable: ${error.message}")
            null
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun buildTokenWebView(
        pageLoaded: CompletableDeferred<Unit>,
        tokenResult: CompletableDeferred<NeteaseYdDeviceSnapshot>
    ): WebView {
        return WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = NETEASE_YD_TOKEN_UA
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    NPLogger.d(NETEASE_YD_TOKEN_TAG, "pageFinished url=$url")
                    if (!pageLoaded.isCompleted) {
                        pageLoaded.complete(Unit)
                    }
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
                            if (!tokenResult.isCompleted) {
                                tokenResult.complete(
                                    NeteaseYdDeviceSnapshot(
                                        token = token.takeIf { it.isNotBlank() }.orEmpty(),
                                        sDeviceId = sDeviceId,
                                        cookies = cookieMap
                                    )
                                )
                            }
                        }.onFailure {
                            NPLogger.w(NETEASE_YD_TOKEN_TAG, "bridge parse failed")
                            if (!tokenResult.isCompleted) {
                                tokenResult.complete(
                                    NeteaseYdDeviceSnapshot(cookies = readCookieMap())
                                )
                            }
                        }
                    }
                },
                NETEASE_YD_TOKEN_BRIDGE
            )
            loadUrl(NETEASE_YD_TOKEN_URL)
        }
    }

    private suspend fun waitPageReady(
        webView: WebView,
        pageLoaded: CompletableDeferred<Unit>
    ): Boolean {
        val loaded = withTimeoutOrNull(NETEASE_YD_PAGE_TIMEOUT_MS.milliseconds) {
            pageLoaded.await()
        } != null
        val cookieMap = readCookieMap()
        val sDeviceIdLength = cookieMap["sDeviceId"]?.length ?: 0
        NPLogger.d(
            NETEASE_YD_TOKEN_TAG,
            "waitPageReady loaded=$loaded currentUrl=${withContext(Dispatchers.Main) { webView.url.orEmpty() }}"
        )
        NPLogger.d(
            NETEASE_YD_TOKEN_TAG,
            "waitPageReady cookieKeys=${cookieMap.keys} sDeviceIdLength=$sDeviceIdLength"
        )
        return loaded
    }

    private suspend fun waitFingerprintApiReady(webView: WebView, useWatchman: Boolean): Boolean {
        val deadline = System.currentTimeMillis() + NETEASE_YD_READY_TIMEOUT_MS
        var attempt = 0
        while (System.currentTimeMillis() < deadline) {
            attempt += 1
            val script = if (useWatchman) WATCHMAN_READY_SCRIPT else READY_CHECK_SCRIPT
            val ready = evaluateJson(webView, script)?.optBoolean("ready") == true
            NPLogger.d(NETEASE_YD_TOKEN_TAG, "waitFingerprintApiReady attempt=$attempt ready=$ready")
            if (ready) {
                return true
            }
            delay(NETEASE_YD_READY_POLL_MS.milliseconds)
        }
        return false
    }

    private suspend fun requestToken(webView: WebView, watchmanBusinessId: String?) {
        NPLogger.d(NETEASE_YD_TOKEN_TAG, "requestToken start")
        val script = watchmanBusinessId?.let { buildWatchmanTokenScript(it) } ?: buildRequestTokenScript()
        evaluateRaw(webView, script)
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

    private suspend fun evaluateJson(webView: WebView, script: String): JSONObject? {
        val raw = evaluateRaw(webView, script) ?: return null
        val normalized = raw.decodeJsStringLiteral()
        return runCatching { JSONObject(normalized) }
            .onFailure { error ->
                NPLogger.w(NETEASE_YD_TOKEN_TAG, "evaluateJson failed raw=${normalized.take(160)}", error)
            }
            .getOrNull()
    }

    private suspend fun evaluateRaw(webView: WebView, script: String): String? {
        return withContext(Dispatchers.Main) {
            val deferred = CompletableDeferred<String?>()
            webView.evaluateJavascript(script, ValueCallback { value ->
                if (!deferred.isCompleted) {
                    deferred.complete(value)
                }
            })
            deferred.await()
        }
    }

    private suspend fun destroyWebView(webView: WebView) = withContext(Dispatchers.Main) {
        runCatching {
            webView.removeJavascriptInterface(NETEASE_YD_TOKEN_BRIDGE)
            webView.stopLoading()
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            webView.loadUrl("about:blank")
            webView.destroy()
        }.onFailure { error ->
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
