package moe.ouom.neriplayer.platform.netease.api.auth

import android.app.Application
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 取评论令牌的 WebView 与 YouTube 后台 WebView 共用渲染进程，渲染进程退出时既不能拖垮应用，也不能让调用一直挂起 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NeteaseYdDeviceTokenRendererGoneTest {

    @Before
    fun useTestMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `renderer exit during a pending script ends the call with the cookie snapshot`() = runTest {
        val created = mutableListOf<WebView>()
        val provider = NeteaseYdDeviceTokenProvider(RuntimeEnvironment.getApplication()) { context ->
            WebView(context).also(created::add)
        }
        CookieManager.getInstance().setCookie(TOKEN_PAGE_URL, "sDeviceId=device-1")
        val call = async { provider.getSnapshot(watchmanBusinessId = "comment-business") }
        runCurrent()
        val webView = created.single()
        val client = shadowOf(webView).webViewClient
        client.onPageFinished(webView, TOKEN_PAGE_URL)
        runCurrent()
        // 渲染进程已退出时 evaluateJavascript 的回调永远不会到来，调用停在就绪探测上
        assertNotNull(shadowOf(webView).lastEvaluatedJavascript)
        assertFalse(call.isCompleted)

        val handled = client.onRenderProcessGone(webView, rendererGone(didCrash = false))
        runCurrent()

        assertTrue(handled)
        assertTrue(shadowOf(webView).wasDestroyCalled())
        // 已退出的实例不能再加载 about:blank
        assertEquals(TOKEN_PAGE_URL, shadowOf(webView).lastLoadedUrl)
        assertTrue(call.isCompleted)
        val snapshot = call.await()
        assertEquals("", snapshot.token)
        assertEquals("device-1", snapshot.cookies["sDeviceId"])
    }

    @Test
    fun `renderer crash before the page finishes ends the call with an empty snapshot`() = runTest {
        val created = mutableListOf<WebView>()
        val provider = NeteaseYdDeviceTokenProvider(RuntimeEnvironment.getApplication()) { context ->
            WebView(context).also(created::add)
        }
        val call = async { provider.getSnapshot() }
        runCurrent()
        val webView = created.single()

        val handled = shadowOf(webView).webViewClient.onRenderProcessGone(webView, rendererGone(didCrash = true))
        runCurrent()

        assertTrue(handled)
        assertTrue(shadowOf(webView).wasDestroyCalled())
        assertEquals(TOKEN_PAGE_URL, shadowOf(webView).lastLoadedUrl)
        assertTrue(call.isCompleted)
        assertEquals(NeteaseYdDeviceSnapshot(), call.await())
    }

    private fun rendererGone(didCrash: Boolean): RenderProcessGoneDetail =
        mock(RenderProcessGoneDetail::class.java).also { detail ->
            `when`(detail.didCrash()).thenReturn(didCrash)
            `when`(detail.rendererPriorityAtExit()).thenReturn(WebView.RENDERER_PRIORITY_WAIVED)
        }

    private companion object {
        const val TOKEN_PAGE_URL = "https://music.163.com/"
    }
}
