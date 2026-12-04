package moe.ouom.neriplayer.activity.auth

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** 网页登录页的渲染进程退出时只关闭登录页：不能连带结束登录进程，也不能回传登录结果覆盖已保存的登录态 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WebLoginRendererGoneTest {

    @Test
    fun `bilibili login closes without a result when its renderer exits`() {
        assertClosesOnRendererExit(BiliWebLoginActivity::class.java)
    }

    @Test
    fun `netease login closes without a result when its renderer exits`() {
        assertClosesOnRendererExit(NeteaseWebLoginActivity::class.java)
    }

    @Test
    fun `youtube login closes without a result when its renderer exits`() {
        assertClosesOnRendererExit(YouTubeWebLoginActivity::class.java)
    }

    private fun <T : Activity> assertClosesOnRendererExit(activityClass: Class<T>) {
        val controller = Robolectric.buildActivity(activityClass).setup()
        val activity = controller.get()
        val webView = activity.window.decorView.findWebViews().single()

        val handled = shadowOf(webView).webViewClient.onRenderProcessGone(webView, killedRenderer())

        assertTrue(handled)
        assertTrue(shadowOf(webView).wasDestroyCalled())
        assertNull(webView.parent)
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertEquals(
            activity.getString(CoreCommonR.string.web_login_renderer_gone),
            ShadowToast.getTextOfLatestToast()
        )

        controller.pause().stop().destroy()
        // 关闭过程中的生命周期回调不能再操作已销毁的 WebView
        assertFalse(shadowOf(webView).wasOnPauseCalled())
    }

    private fun View.findWebViews(): List<WebView> = when (this) {
        is WebView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).findWebViews() }
        else -> emptyList()
    }

    private fun killedRenderer(): RenderProcessGoneDetail =
        mock(RenderProcessGoneDetail::class.java).also { detail ->
            `when`(detail.didCrash()).thenReturn(false)
            `when`(detail.rendererPriorityAtExit()).thenReturn(WebView.RENDERER_PRIORITY_WAIVED)
        }
}
