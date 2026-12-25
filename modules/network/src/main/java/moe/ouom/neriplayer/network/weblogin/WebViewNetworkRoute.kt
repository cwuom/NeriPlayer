package moe.ouom.neriplayer.network.weblogin

import android.content.Context
import android.net.ConnectivityManager
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns

/** 装代理最多等这么久，WebView 不回应时不能让后面的网页一直排队 */
internal const val WEB_PROXY_INSTALL_TIMEOUT_MS = 10_000L

internal class WebProxyTransitions(
    private val desired: () -> Proxy?,
    private val install: suspend (Proxy?) -> Boolean
) {
    private val lock = Mutex()
    private var applied: Proxy? = null

    /** 上一次没等到结果，WebView 现在走哪条路说不准，要重新装 */
    private var uncertain = false

    /** 有网页等过代理以后才为 true */
    @Volatile
    var used = false
        private set

    suspend fun awaitCurrent(allowSystemDirect: () -> Boolean = { false }): Boolean = lock.withLock {
        used = true
        var target = desired()
        while (uncertain || target != applied) {
            val installed = installInTime(target)
            val latest = desired()
            if (!installed && latest == target) {
                return@withLock staysOnSystemRoute(target) && allowSystemDirect()
            }
            target = latest
        }
        true
    }

    private fun staysOnSystemRoute(target: Proxy?): Boolean =
        target == Proxy.NO_PROXY && applied == null && !uncertain

    private suspend fun installInTime(target: Proxy?): Boolean {
        val wasUncertain = uncertain
        // 超时或中途取消都停在这里，之后装上没装上都不知道
        uncertain = true
        val installed = withTimeoutOrNull(WEB_PROXY_INSTALL_TIMEOUT_MS.milliseconds) { install(target) } ?: return false
        uncertain = wasUncertain && !installed
        if (installed) applied = target
        return installed
    }
}

internal fun webProxyConfig(route: Proxy?): ProxyConfig? {
    if (route == null) return null
    val builder = ProxyConfig.Builder()
    if (route == Proxy.NO_PROXY) return builder.addDirect().build()
    val address = requireNotNull(route.address() as? InetSocketAddress)
    val scheme = if (route.type() == Proxy.Type.SOCKS) "socks5" else "http"
    val url = URI(scheme, null, address.hostString, address.port, null, null, null)
    return builder.addProxyRule(url.toASCIIString()).build()
}

object WebViewNetworkRoute {
    private const val TAG = "NERI-WebViewRoute"
    private val immediateExecutor = Executor { it.run() }
    private val transitions = WebProxyTransitions({ DynamicProxySelector.overrideProxy }, ::install)

    /**
     * 网络设置变了，让已经打开的网页跟着换
     *
     * 装代理要在主线程加载整个 WebView，没用过网页时不值得；每个联网的网页打开前都会自己等 [awaitCurrent]
     */
    fun refresh(scope: CoroutineScope, context: Context) {
        if (!transitions.used) return
        scope.launch { awaitCurrent(context) }
    }

    suspend fun awaitBackgroundAuthRoute(context: Context): Boolean =
        awaitCurrent(context) && supportsBackgroundAuthDns(NetworkDns.usesDnsOverHttps, DynamicProxySelector.overrideProxy)

    suspend fun awaitCurrent(context: Context): Boolean = withContext(Dispatchers.Main.immediate) {
        transitions.awaitCurrent {
            // older WebView providers can use the platform route if Android confirms it is direct
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            runCatching {
                connectivity != null && connectivity.activeNetwork != null && connectivity.defaultProxy == null
            }.getOrDefault(false)
        }.also { ready -> if (!ready) NPLogger.w(TAG, "WebView route is not ready") }
    }

    private suspend fun install(route: Proxy?): Boolean {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                NPLogger.w(TAG, "WebView cannot override its proxy, requested route=${route ?: "follow system"}")
                return false
            }
            val controller = ProxyController.getInstance()
            val config = webProxyConfig(route)
            if (config == null) {
                suspendCancellableCoroutine { done -> controller.clearProxyOverride(immediateExecutor) { done.resume(Unit) } }
            } else {
                suspendCancellableCoroutine { done ->
                    controller.setProxyOverride(config, immediateExecutor) { done.resume(Unit) }
                }
            }
            NPLogger.d(TAG, "WebView proxy installed: ${route ?: "follow system"}")
            return true
        } catch (error: CancellationException) {
            throw error
        } catch (error: RuntimeException) {
            // the WebView provider can be missing or updating while the app is running
            NPLogger.w(TAG, "WebView proxy install failed, route=${route ?: "follow system"}", error)
            return false
        } catch (error: LinkageError) {
            NPLogger.w(TAG, "WebView provider cannot install proxy, route=${route ?: "follow system"}", error)
            return false
        }
    }
}

// WebView 不使用 OkHttp 的 DoH，只有明确安装的代理能代它解析认证站点的域名
internal fun supportsBackgroundAuthDns(usesDnsOverHttps: Boolean, proxy: Proxy?): Boolean =
    !usesDnsOverHttps || proxy?.address() != null
