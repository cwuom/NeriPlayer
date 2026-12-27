package moe.ouom.neriplayer.platform.youtube.api.challenge

import android.app.Application
import android.content.pm.PackageInfo
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mockConstruction
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class YouTubeEjsWebViewFallbackSolverTest {

    @Before
    fun useTestMainDispatcher() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `without a WebView provider neither fallback warmup nor solving downloads a script`() = runTest {
        val requests = ScriptRequests()
        try {
            ShadowWebView.setCurrentWebViewPackage(null)
            requests.release.countDown()
            assertFalse(requests.solver.warmPlayerScriptAsync(PLAYER_JS_URL))
            assertEquals(0, requests.gets.get())
            val result = requests.solver.solveDetailedAsync(PLAYER_JS_URL, "sig")
            assertEquals(YouTubeJsChallengeSolveStatus.SCRIPT_EVALUATION_FAILED, result.status)
            assertEquals(0, requests.gets.get())
        } finally {
            requests.close()
        }
    }

    @Test
    fun `cancelling the only script loader cancels its call and permits a fresh GET`() = runTest {
        val url = PLAYER_JS_URL.replace("/test/", "/cancel/")
        val requests = ScriptRequests(url)
        val owner = async { requests.solver.warmPlayerScriptAsync(url) }
        try {
            val call = requests.entered.await()
            owner.cancelAndJoin()
            assertTrue(call.isCanceled())
            assertEquals(1, requests.gets.get())
            val result = requests.solver.solveDetailedAsync(url, "sig")
            assertEquals(2, requests.gets.get())
            assertEquals("WebView reached", result.cause?.message)
        } finally {
            requests.close()
        }
    }

    @Test
    fun `warmup and solving share one GET across cancellation while another version loads`() = runTest {
        val requests = ScriptRequests()
        val solver = requests.solver
        val warmup = async { solver.warmPlayerScriptAsync(PLAYER_JS_URL) }
        try {
            val call = requests.entered.await()
            withContext(Dispatchers.IO) {
                // 在同一个 IO 调度器上直接执行到挂起点，确保等待方已进入脚本读取
                val cancelled = async(start = CoroutineStart.UNDISPATCHED) { solver.solveDetailedAsync(PLAYER_JS_URL, "sig") }
                cancelled.cancelAndJoin()
                val waiter = async(start = CoroutineStart.UNDISPATCHED) { solver.solveDetailedAsync(PLAYER_JS_URL, "sig") }
                assertFalse(waiter.isCompleted)
                assertEquals(1, requests.gets.get())
                val other = solver.solveDetailedAsync(PLAYER_JS_URL.replace("/test/", "/other/"), "sig")
                assertEquals(YouTubeJsChallengeSolveStatus.SCRIPT_EVALUATION_FAILED, other.status)
                assertEquals(1, requests.otherGets.get())
                warmup.cancelAndJoin()
                assertFalse(call.isCanceled())
                requests.release.countDown()
                val result = waiter.await()
                assertEquals(YouTubeJsChallengeSolveStatus.SCRIPT_EVALUATION_FAILED, result.status)
                assertEquals("WebView reached", result.cause?.message)
            }
            warmup.join()
            assertTrue(warmup.isCancelled)
            assertEquals(1, requests.gets.get())
        } finally {
            requests.close()
        }
    }

    @Test
    fun `a failed script GET lets the waiter retry once and the next request recover`() = runTest {
        val url = PLAYER_JS_URL.replace("/test/", "/retry/")
        val requests = ScriptRequests(url, failures = 2)
        val solver = requests.solver
        val owner = async { solver.solveDetailedAsync(url, "sig") }
        try {
            requests.entered.await()
            withContext(Dispatchers.IO) {
                val waiter = async(start = CoroutineStart.UNDISPATCHED) { solver.solveDetailedAsync(url, "sig") }
                assertFalse(waiter.isCompleted)
                assertEquals(1, requests.gets.get())
                requests.release.countDown()
                assertEquals(YouTubeJsChallengeSolveStatus.PLAYER_SCRIPT_FETCH_FAILED, waiter.await().status)
            }
            assertEquals(YouTubeJsChallengeSolveStatus.PLAYER_SCRIPT_FETCH_FAILED, owner.await().status)
            assertEquals(2, requests.gets.get())
            assertFalse(solver.warmPlayerScriptAsync(url))
            assertEquals(3, requests.gets.get())
            assertTrue(YouTubePlayerScriptStore(RuntimeEnvironment.getApplication()).read(url) != null)
        } finally {
            requests.close()
        }
    }

    private class ScriptRequests(url: String = PLAYER_JS_URL, failures: Int = 0) {
        val entered = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val gets = AtomicInteger()
        val otherGets = AtomicInteger()
        private val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val sameVersion = request.url.toString() == url
            val attempt = (if (sameVersion) gets else otherGets).incrementAndGet()
            if (sameVersion && attempt == 1) {
                entered.complete(chain.call())
                check(release.await(5, TimeUnit.SECONDS))
            }
            val code = if (attempt <= failures) 503 else 200
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body("var player = {};".padEnd(PLAYER_SCRIPT_MIN_LENGTH).toResponseBody()).build()
        }.build()
        val solver = YouTubeEjsChallengeSolver(RuntimeEnvironment.getApplication(), http)
        private val views = mockConstruction(WebView::class.java) { view, _ ->
            `when`(view.settings).thenThrow(IllegalStateException("WebView reached"))
        }

        init {
            ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { setLongVersionCode(5111_000_00L) })
        }

        fun close() {
            release.countDown()
            views.close()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun `missing provider skips the page until an older WebView becomes available`() = runTest {
        val application = RuntimeEnvironment.getApplication()
        val directory = application.cacheDir.resolve("youtube/ejs_webview")
        var creations = 0
        val reachedFactory = IOException("factory reached")
        val solver = YouTubeEjsWebViewFallbackSolver(application) {
            creations++
            throw reachedFactory
        }

        ShadowWebView.setCurrentWebViewPackage(null)
        solver.warm(PLAYER_JS_URL, "first")
        val unavailable = solver.solve(PLAYER_JS_URL, "second", "sig", null)
        assertEquals(YouTubeJsChallengeSolveStatus.SCRIPT_EVALUATION_FAILED, unavailable.status)
        assertEquals(0, creations)
        assertEquals(0, directory.listFiles().orEmpty().size)

        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { setLongVersionCode(5111_000_00L) })
        val restored = solver.solve(PLAYER_JS_URL, "third", "sig", null)
        assertEquals(reachedFactory.message, restored.cause?.message)
        assertEquals(1, creations)
        assertTrue(directory.resolve("session.html").isFile)
    }

    @Test
    fun `a WebView created on main while the caller is cancelled is destroyed`() = runTest {
        val created = mutableListOf<WebView>()
        lateinit var caller: Job
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply { setLongVersionCode(5111_000_00L) })
        val solver = YouTubeEjsWebViewFallbackSolver(RuntimeEnvironment.getApplication()) { context ->
            WebView(context).also { webView ->
                created += webView
                caller.cancel()
            }
        }

        caller = launch { solver.warm(PLAYER_JS_URL, "var player = {};") }
        caller.join()

        assertTrue(caller.isCancelled)
        assertTrue(shadowOf(created.single()).wasDestroyCalled())
    }

    private companion object {
        const val PLAYER_JS_URL = "https://www.youtube.com/s/player/test/player_ias.vflset/en_US/base.js"
    }
}
