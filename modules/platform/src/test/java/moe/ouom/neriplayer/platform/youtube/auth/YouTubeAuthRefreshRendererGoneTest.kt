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
import okhttp3.OkHttpClient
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

    private fun killedRenderer(): RenderProcessGoneDetail =
        mock(RenderProcessGoneDetail::class.java).also { detail ->
            `when`(detail.didCrash()).thenReturn(false)
            `when`(detail.rendererPriorityAtExit()).thenReturn(WebView.RENDERER_PRIORITY_WAIVED)
        }
}
