package moe.ouom.neriplayer.network.http

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OkHttpCallExecuteTest {
    private fun call(interceptor: Interceptor): Call =
        OkHttpClient.Builder().addInterceptor(interceptor).build().newCall(Request.Builder().url("https://example.com").build())

    private fun answering(body: String) = call { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()
    }

    @Test
    fun `the answer is handed on and failures reach the caller`() = runBlocking {
        assertEquals("200:payload", answering("payload").executeCancellable { "${it.code}:${it.body.string()}" })
        val malformed = runCatching { answering("{").executeCancellable<Int> { throw IllegalStateException("malformed") } }.exceptionOrNull()
        assertTrue("$malformed", malformed is IllegalStateException && malformed.message == "malformed")
        val offline = runCatching { call { throw IOException("offline") }.executeCancellable { it.code } }.exceptionOrNull()
        assertTrue("$offline", offline is IOException && offline.message == "offline")
    }

    @Test(timeout = 20_000L)
    fun `a call nobody waits for is hung up`() {
        val started = CompletableDeferred<Call>()
        val stuck = call { chain ->
            started.complete(chain.call())
            while (!chain.call().isCanceled()) Thread.sleep(5L)
            throw IOException("Canceled")
        }

        val finished = runBlocking {
            val waiting = launch(Dispatchers.IO) { stuck.executeCancellable { it.code } }
            val running = started.await()
            waiting.cancel()
            // 没断开的话请求会一直占着线程，这里替它断开，测试才能结束
            (withTimeoutOrNull(2_000L) { waiting.join() } != null).also { running.cancel() }
        }

        assertTrue("the call kept its thread", finished)
    }
}
