@file:OptIn(ExperimentalNativeApi::class)

package moe.ouom.neriplayer.kmp

import kotlin.experimental.ExperimentalNativeApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.kmp.app.surviveUnexpectedErrors

class UnexpectedErrorsTest {
    /** 测试库也记下了这里故意报的错，不取走的话，会算到下一个用 `runTest` 的测试头上 */
    @AfterTest
    fun putBack() {
        setUnhandledExceptionHook(null)
        try {
            runTest {}
        } catch (_: IllegalStateException) {
            // 就是上面故意报的那个
        }
    }

    @Test
    fun aFailedJobEndsAloneAndItsMessageStaysOutOfTheReport() = runBlocking {
        val reported = CompletableDeferred<String>()
        surviveUnexpectedErrors { reported.complete(it) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch { error("https://music.example/rest/stream?t=secret") }
        val report = withTimeout(60_000) { reported.await() }
        assertContains(report, "IllegalStateException")
        assertFalse("secret" in report, report)
        assertEquals("still here", withTimeout(60_000) { scope.async { "still here" }.await() })
    }
}
