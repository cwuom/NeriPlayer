package moe.ouom.neriplayer.platform.youtube.auth

import android.content.Context
import android.webkit.WebView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeAuthRefreshCleanupTest {
    @Test
    fun `cancelled refresh still destroys its WebView and completes its pending load`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val manager = manager()
            val webView = mock(WebView::class.java)
            val pending = CompletableDeferred<Boolean>()
            manager.webViewForTest = webView
            manager.pendingPageLoadForTest = pending
            manager.webViewUserAgentForTest = "synthetic-agent"
            val caller = launch {
                try {
                    awaitCancellation()
                } finally {
                    manager.releaseWebViewForTest()
                }
            }
            runCurrent()

            caller.cancelAndJoin()

            verify(webView).stopLoading()
            verify(webView).destroy()
            assertTrue(pending.isCompleted)
            assertFalse(pending.await())
            assertNull(manager.webViewForTest)
            assertNull(manager.pendingPageLoadForTest)
            assertTrue(manager.webViewUserAgentForTest.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `stop loading failure still destroys the WebView and clears ownership`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val manager = manager()
            val webView = mock(WebView::class.java)
            doThrow(IllegalStateException("synthetic stopped renderer")).`when`(webView).stopLoading()
            manager.webViewForTest = webView

            manager.releaseWebViewForTest()

            verify(webView).destroy()
            assertNull(manager.webViewForTest)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun manager(): YouTubeAuthAutoRefreshManager {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        return YouTubeAuthAutoRefreshManager(context, { OkHttpClient() }, RefreshTestAuthStore()) { true }
    }
}
