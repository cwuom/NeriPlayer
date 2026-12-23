package moe.ouom.neriplayer.activity.auth.mod

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModWebLoginActivityTest {
    private val page = ModWebLoginPage("Demo", "https://example.com/login", emptyList(), listOf("example.com"))
    private val intent: Intent get() = ModWebLoginContract().createIntent(ApplicationProvider.getApplicationContext(), page)
    private val cookies get() = CookieManager.getInstance()

    private fun open(state: Bundle? = null) = Robolectric.buildActivity(ModWebLoginActivity::class.java, intent)
        .create(state).start().resume().also { shadowOf(Looper.getMainLooper()).idle() }

    private inline fun <reified T : View> ModWebLoginActivity.view(): T = all(window.decorView).filterIsInstance<T>().first()
    private fun all(view: View): Sequence<View> =
        sequenceOf(view) + ((view as? ViewGroup)?.children?.flatMap(::all) ?: emptySequence())

    @Test
    fun aSignInGoesOnAfterTheSystemClosedThePage() {
        cookies.setCookie(page.url, "old=1")
        val first = open()
        assertNull("what another mod left behind is gone", cookies.getCookie(page.url))
        cookies.setCookie(page.url, "step=1")
        first.get().view<WebView>().loadUrl("https://example.com/second")
        val state = Bundle().also { first.saveInstanceState(it) }
        first.pause().stop().destroy()
        assertEquals("step=1", cookies.getCookie(page.url))

        val second = open(state)
        assertEquals("step=1", cookies.getCookie(page.url))
        assertEquals("https://example.com/second", second.get().view<WebView>().url)
        second.get().finish()
        second.pause().stop().destroy()
        assertNull("nothing stays once the page is closed", cookies.getCookie(page.url))
    }

    private fun pass(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    private fun ended() = ShadowProcess.wasKilled(Process.myPid())

    @Test
    fun theProcessEndsOnceThePageIsClosedForGood() {
        ShadowProcess.clearKilledProcesses()
        val context = ApplicationProvider.getApplicationContext<Application>()
        val declared = context.packageManager.getActivityInfo(ComponentName(context, ModWebLoginActivity::class.java), 0)
        assertTrue("only its own process may end", declared.processName.endsWith(":mod_web_login"))

        open().also { it.get().finish() }.pause().stop().destroy()
        pass(1_000)
        val next = open()
        pass(5_000)
        assertFalse("another page was opened in time", ended())
        next.pause().stop().destroy()
        pass(5_000)
        assertFalse("the system closed it, the user is still signing in", ended())
        open().also { it.get().finish() }.pause().stop().destroy()
        pass(5_000)
        assertTrue(ended())
        ShadowProcess.clearKilledProcesses()
    }

    @Test
    fun theFirstPageIsNamedWhileItLoads() {
        val activity = open().get()
        assertEquals("example.com", activity.view<MaterialToolbar>().subtitle)
        val web = activity.view<WebView>()
        val bar = activity.view<LinearProgressIndicator>()
        web.webChromeClient!!.onProgressChanged(web, 40)
        assertEquals(View.VISIBLE to 40, bar.visibility to bar.progress)
        web.webChromeClient!!.onProgressChanged(web, 100)
        assertEquals(View.INVISIBLE, bar.visibility)
    }

    @Test
    fun thePathsThePageWentThroughAreKeptWithoutWhatFollowsThem() {
        val controller = open()
        val web = controller.get().view<WebView>()
        fun visited() = Bundle().also { controller.saveInstanceState(it) }.getStringArrayList("visited").orEmpty()
        web.webViewClient.doUpdateVisitedHistory(web, "https://example.com/auth/back?code=secret#top", false)
        assertEquals("https://example.com/auth/back", visited().last())
        for (page in 1..200) web.webViewClient.doUpdateVisitedHistory(web, "https://example.com/$page", false)
        assertEquals("a page that changes its address all the time", 50, visited().size)
        assertEquals("https://example.com/200", visited().last())
    }

    /** 登录网页里的图片和脚本也不能替模组去碰路由器 */
    @Test
    fun whatThePageLoadsStaysOutOfTheLocalNetwork() {
        val web = open().get().view<WebView>()
        fun ask(address: String) = web.webViewClient.shouldInterceptRequest(
            web, mock(WebResourceRequest::class.java).also { `when`(it.url).thenReturn(Uri.parse(address)) }
        )
        assertEquals(403, ask("https://192.168.1.1/logo.png")?.statusCode)
        assertEquals(403, ask("http://localhost:8790/")?.statusCode)
        assertNull(ask("https://cdn.example.net/app.js"))
        assertNull(ask("data:image/png;base64,AA=="))
    }

    @Test
    fun theEndOfALongAddressStaysVisible() {
        val activity = open().get()
        val web = activity.view<WebView>()
        val host = "accounts.example.com.".repeat(4) + "evil.test"
        web.webViewClient.doUpdateVisitedHistory(web, "https://$host/login", false)
        val subtitle = activity.view<MaterialToolbar>().children.filterIsInstance<TextView>().single { it.text.toString() == host }
        assertEquals(TextUtils.TruncateAt.START, subtitle.ellipsize)
    }
}
