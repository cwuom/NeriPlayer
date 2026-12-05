package moe.ouom.neriplayer.platform.youtube.api.potoken

import android.app.Application
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #841：后台取 token 的 WebView 不接管渲染进程退出时，系统回收渲染进程会连带杀掉整个应用 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class YouTubeWebPoTokenRendererGoneTest {

    @Before
    fun useTestMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a renderer killed for memory is handled and the dead WebView is released`() = runTest {
        val provider = provider()
        val webView = checkNotNull(provider.ensureWebViewForTest())

        val handled = shadowOf(webView).webViewClient.onRenderProcessGone(webView, rendererGone(didCrash = false))

        assertTrue(handled)
        assertTrue(shadowOf(webView).wasDestroyCalled())
        assertNull(provider.webViewForTest)
    }

    @Test
    fun `a crashed renderer is handled as well`() = runTest {
        val provider = provider()
        val webView = checkNotNull(provider.ensureWebViewForTest())

        val handled = shadowOf(webView).webViewClient.onRenderProcessGone(webView, rendererGone(didCrash = true))

        assertTrue(handled)
        assertTrue(shadowOf(webView).wasDestroyCalled())
    }

    @Test
    fun `a WebView still queued for destruction reports the renderer exit as handled`() = runTest {
        val provider = provider()
        val stale = checkNotNull(provider.ensureWebViewForTest())
        // 后台线程清理时销毁排在主线程队列里，渲染进程可能先一步退出
        thread { provider.clearSession() }.join()
        val current = checkNotNull(provider.ensureWebViewForTest())

        val handled = shadowOf(stale).webViewClient.onRenderProcessGone(stale, rendererGone(didCrash = false))

        assertTrue(handled)
        assertSame(current, provider.webViewForTest)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(stale).wasDestroyCalled())
        assertFalse(shadowOf(current).wasDestroyCalled())
    }

    @Test
    fun `clearing the session off the main thread destroys the detached WebView`() = runTest {
        val provider = provider()
        val webView = checkNotNull(provider.ensureWebViewForTest())

        thread { provider.clearSession() }.join()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(shadowOf(webView).wasDestroyCalled())
        assertNull(provider.webViewForTest)
    }

    @Test
    fun `a renderer exit while minting ends the request without rebuilding the page`() = runTest {
        val provider = provider()
        val request = async { provider.getWebRemixGvsPoToken(
            "video",
            YouTubeGvsPoTokenSession(visitorData = "visitor", remoteHost = "music.youtube.com")
        ) }

        val webView = awaitScript(provider) { "readyState" in it && BRIDGE_NAME !in it }
        shadowOf(webView).lastEvaluatedJavascriptCallback.onReceiveValue(JSONObject.quote(READY_PAGE_SNAPSHOT))
        awaitScript(provider) { BRIDGE_NAME in it }
        shadowOf(webView).webViewClient.onRenderProcessGone(webView, rendererGone(didCrash = false))

        assertNull(request.await())
        assertNull(provider.webViewForTest)
    }

    private fun TestScope.awaitScript(provider: YouTubeWebPoTokenProvider, matches: (String) -> Boolean): WebView {
        repeat(SCRIPT_POLL_LIMIT) {
            val webView = provider.webViewForTest
            val script = webView?.let { shadowOf(it).lastEvaluatedJavascript }
            if (webView != null && script != null && matches(script)) return webView
            advanceTimeBy(SCRIPT_POLL_STEP_MS)
            runCurrent()
        }
        error("expected script was never evaluated")
    }

    private fun provider() = YouTubeWebPoTokenProvider(
        context = RuntimeEnvironment.getApplication(),
        authProvider = { YouTubeAuthBundle() },
        webSession = IdleWebSession
    )

    private fun rendererGone(didCrash: Boolean): RenderProcessGoneDetail =
        mock(RenderProcessGoneDetail::class.java).also { detail ->
            `when`(detail.didCrash()).thenReturn(didCrash)
            `when`(detail.rendererPriorityAtExit()).thenReturn(WebView.RENDERER_PRIORITY_WAIVED)
        }

    private companion object {
        const val BRIDGE_NAME = "__NERI_YT_WEBPO_BRIDGE__"
        const val SCRIPT_POLL_LIMIT = 200
        const val SCRIPT_POLL_STEP_MS = 100L
        const val READY_PAGE_SNAPSHOT = """{"readyState":"complete","hasYtcfg":true,"hasWebPoClient":true,""" +
            """"bindsGvsTokenToVideoId":false}"""
    }

    private object IdleWebSession : YouTubeWebSession {
        override val isForegroundLoginActive: Boolean = false
        override val foregroundLoginSkipReason: String = ""

        override fun applyAuthCookies(cookieManager: CookieManager, cookies: Map<String, String>) = Unit
    }
}
