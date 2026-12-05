package moe.ouom.neriplayer.platform.youtube.auth

import android.app.Application
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #841：刷新 cookie 的后台 WebView 与取 token 的 WebView 共用渲染进程，同样不能让渲染进程退出拖垮应用 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class YouTubeAuthRefreshRendererGoneTest {

    @Before
    fun useTestMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `renderer exit is handled, the page wait ends and the dead WebView is released`() = runTest {
        val manager = YouTubeAuthAutoRefreshManager(
            RuntimeEnvironment.getApplication(),
            { OkHttpClient() },
            RefreshTestAuthStore()
        ) { true }
        val webView = checkNotNull(manager.ensureWebViewForTest())
        val pending = CompletableDeferred<Boolean>()
        manager.pendingPageLoadForTest = pending

        val handled = shadowOf(webView).webViewClient.onRenderProcessGone(webView, killedRenderer())

        assertTrue(handled)
        assertTrue(pending.isCompleted)
        assertFalse(pending.await())
        assertTrue(shadowOf(webView).wasDestroyCalled())
        assertNull(manager.webViewForTest)
        assertNull(manager.pendingPageLoadForTest)
    }

    @Test
    fun `renderer exit while waiting for the route never loads into the released WebView`() = runTest {
        val enabled = YouTubeFeatureGate.isEnabled()
        YouTubeFeatureGate.update(true)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("".toResponseBody()).build()
        }.build()
        val store = RefreshTestAuthStore(YouTubeAuthBundle(
            cookies = mapOf("__Secure-1PSID" to "synthetic-session", "SAPISID" to "synthetic-binding"),
            savedAt = 1L
        ))
        var released: WebView? = null
        lateinit var manager: YouTubeAuthAutoRefreshManager
        // 路由等待是挂起点，主线程可以在这期间处理渲染进程退出
        manager = YouTubeAuthAutoRefreshManager(RuntimeEnvironment.getApplication(), { client }, store) {
            manager.webViewForTest?.let { view ->
                released = view
                shadowOf(view).webViewClient.onRenderProcessGone(view, killedRenderer())
            }
            true
        }
        try {
            assertFalse(manager.refreshIfNeeded("renderer exit during route wait", force = true).refreshed)

            val view = checkNotNull(released)
            assertNull(shadowOf(view).lastLoadedUrl)
            assertTrue(shadowOf(view).wasDestroyCalled())
        } finally {
            YouTubeFeatureGate.update(enabled)
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun killedRenderer(): RenderProcessGoneDetail =
        mock(RenderProcessGoneDetail::class.java).also { detail ->
            `when`(detail.didCrash()).thenReturn(false)
            `when`(detail.rendererPriorityAtExit()).thenReturn(WebView.RENDERER_PRIORITY_WAIVED)
        }
}
