package moe.ouom.neriplayer.activity.auth.mod

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.TextUtils
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.os.postDelayed
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.R as MaterialR
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.activity.auth.WebLoginBackNavigation
import moe.ouom.neriplayer.activity.auth.WebLoginCompletionWatcher
import moe.ouom.neriplayer.activity.auth.closeLoginAfterRendererGone
import moe.ouom.neriplayer.activity.auth.finishIfWebViewUnavailable
import moe.ouom.neriplayer.activity.auth.installLoginRoute
import moe.ouom.neriplayer.activity.auth.loadLoginUrl
import moe.ouom.neriplayer.activity.auth.logLoginPage
import moe.ouom.neriplayer.activity.enableNeriEdgeToEdge
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.auth.web.clearWebViewLoginState
import moe.ouom.neriplayer.network.security.isAllowedMainFrameRequest
import moe.ouom.neriplayer.ui.feedback.showNeriViewSnackbar
import moe.ouom.neriplayer.util.platform.lockPortraitIfPhone

/** 打开模组音源的登录网页。标题下面一直写着正在看哪个网站，账号密码只有那个网站看得到 */
class ModWebLoginActivity : ComponentActivity() {
    private lateinit var page: ModWebLoginPage
    private lateinit var toolbar: MaterialToolbar
    private lateinit var loadingBar: LinearProgressIndicator
    private var webView: WebView? = null
    private val number = ++lastOpened
    private val visited = LinkedHashSet<String>()
    private val watcher = WebLoginCompletionWatcher(::finishWhenDone)
    private val back = WebLoginBackNavigation({ webView?.canGoBack() == true }) { webView?.goBack() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installLoginRoute()
        if (finishIfWebViewUnavailable()) return
        page = ModWebLoginContract.page(intent) ?: return finish()
        lockPortraitIfPhone()
        enableNeriEdgeToEdge()
        toolbar = titleBar()
        loadingBar = LinearProgressIndicator(this).apply { trackThickness = (PROGRESS_DP * resources.displayMetrics.density).roundToInt() }
        val web = browser()
        webView = web
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(MaterialColors.getColor(this, MaterialR.attr.colorSurface))
            addView(toolbar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(loadingBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val taken = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                view.updatePadding(taken.left, taken.top, taken.right, taken.bottom)
                WindowInsetsCompat.CONSUMED
            }
        })
        onBackPressedDispatcher.addCallback(this, back.callback)
        visited += savedInstanceState?.getStringArrayList(VISITED).orEmpty()
        val leftAt = savedInstanceState?.getString(ADDRESS)
        // 第一个网页还没出来时也说明正在打开哪个网站。以后等换过去了才改，不然旧页面上会写着新网站的名字
        showSite(Uri.parse(leftAt ?: page.url).host.orEmpty())
        lifecycleScope.launch {
            // 上一个模组留下的登录状态不能带进来；被系统回收后重新打开的，接着刚才的页面登录
            if (savedInstanceState == null) clearWebViewLoginState()
            watcher.start()
            web.loadLoginUrl(leftAt ?: page.url)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(ADDRESS, webView?.url?.takeIf(page::mayOpen))
        outState.putStringArrayList(VISITED, ArrayList(visited))
    }

    private fun titleBar() = MaterialToolbar(this).apply {
        title = getString(CoreCommonR.string.mod_login_title, page.title)
        setNavigationIcon(R.drawable.ic_arrow_back_24)
        setNavigationOnClickListener { finish() }
        inflateMenu(R.menu.menu_netease_web_login)
        setOnMenuItemClickListener(::onMenu)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun browser() = WebView(this).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // 不少网站看到内嵌浏览器的标记就不让登录
        settings.userAgentString = settings.userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webViewClient = Client()
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                loadingBar.setProgressCompat(newProgress, true)
                // 留着位置，加载完时网页不会往上跳
                loadingBar.visibility = if (newProgress < DONE) View.VISIBLE else View.INVISIBLE
            }
        }
    }

    private fun onMenu(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_refresh -> webView?.reload()
            R.id.action_read_cookie -> {
                val cookies = cookies()
                if (cookies.isNotEmpty()) deliver(cookies)
                else webView?.let { showNeriViewSnackbar(it, getString(CoreCommonR.string.snackbar_cookie_empty), Snackbar.LENGTH_SHORT) }
            }
        }
        return true
    }

    private fun cookies(): Map<String, String> =
        readCookies(page.cookieAddresses(visited).mapNotNull(CookieManager.getInstance()::getCookie))

    private fun finishWhenDone(): Boolean = cookies().let { cookies -> page.isDone(cookies).also { if (it) deliver(cookies) } }

    private fun deliver(cookies: Map<String, String>) {
        val web = webView ?: return
        val answer = ModWebLoginAnswer(cookies, web.url.orEmpty(), web.settings.userAgentString, page.attempt)
        setResult(RESULT_OK, ModWebLoginContract.result(answer))
        finish()
    }

    override fun onDestroy() {
        watcher.stop()
        webView?.destroy()
        webView = null
        // 没有打开过网页时也没有要清的，设备上可能根本没有 WebView
        if (isFinishing && ::toolbar.isInitialized) leave()
        super.onDestroy()
    }

    /** 交给模组以后，这里不再留着登录状态。清完就结束这个单独的进程，浏览器留在里面要占一百多兆 */
    private fun leave() {
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            Handler(Looper.getMainLooper()).postDelayed(QUIT_DELAY_MILLIS) {
                // 等的时候又打开了一次登录页就留着
                if (number == lastOpened) Process.killProcess(Process.myPid())
            }
        }
    }

    private fun showSite(host: String) {
        toolbar.subtitle = host
        // 地址太长时省略开头，它到底属于哪个网站看的是末尾
        toolbar.children.filterIsInstance<TextView>().filter { it.text.toString() == host }.forEach { it.ellipsize = TextUtils.TruncateAt.START }
    }

    private inner class Client : WebViewClient() {
        /** 一个地址只换一次，网站非要跳回明文时停在原来的网页，不会来回跳 */
        private val secured = mutableSetOf<String>()

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (isAllowedMainFrameRequest(request) { page.mayOpen(it.toString()) }) return false
            page.secured(request.url.toString())?.takeIf { page.mayOpen(it) && secured.add(it) }?.let(view::loadUrl)
            return true
        }

        /** 在后台线程上调用，返回空表示照常去取 */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (page.mayReach(request.url.host)) null
            else WebResourceResponse("text/plain", "utf-8", REFUSED, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            val address = Uri.parse(url)
            // 只用来找 Cookie。有的 Cookie 限定在某个路径下，所以路径也要记，问号后面的用不着
            visited += "${address.scheme}://${address.encodedAuthority}${address.encodedPath.orEmpty()}"
            if (visited.size > MAX_VISITED) visited -= visited.first()
            showSite(address.host.orEmpty())
            back.refresh()
        }

        override fun onPageFinished(view: WebView, url: String) {
            logLoginPage(TAG, "finished", url)
            watcher.scheduleCheck()
        }

        // 返回 false 时渲染进程崩溃会连带结束整个登录进程
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            watcher.stop()
            webView = null
            closeLoginAfterRendererGone(view, detail, TAG)
            return true
        }
    }

    private companion object {
        const val TAG = "ModWebLogin"
        const val ADDRESS = "address"
        const val VISITED = "visited"

        /** 网页自己就能不停地换地址，不能跟着一直记 */
        const val MAX_VISITED = 50
        const val PROGRESS_DP = 2
        const val DONE = 100
        const val REFUSED = 403

        /** 网站存储没有清完的通知，多等一会儿 */
        const val QUIT_DELAY_MILLIS = 2_000L

        /** 每打开一次登录页加一 */
        var lastOpened = 0
    }
}
