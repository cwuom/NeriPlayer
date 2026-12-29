package moe.ouom.neriplayer.api.sync.webdav

import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.testutil.executorExpecting
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavArchiveReadCallTest {
    @Test fun `cancelling a directory listing returns before the server answers`() = runBlocking {
        val listing = CompletableDeferred<Call>()
        val answer = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            listing.complete(chain.call())
            answer.await()
            throw IOException("late answer")
        }.build()
        try {
            val job = launch(Dispatchers.Default) {
                WebDavApiClient("test-user", "test-password", client, "auth").listArchiveETags("http://127.0.0.1/manifest", null)
            }
            val call = listing.await()
            withTimeout(10_000) { job.cancelAndJoin() }
            assertTrue(call.isCanceled())
        } finally {
            answer.countDown()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun `archive interceptor cancellation preserves the original cancellation instance`() = runBlocking {
        val cancelled = CancellationException("synthetic interceptor cancellation")
        val client = OkHttpClient.Builder()
            .dispatcher(Dispatcher(executorExpecting { it === cancelled }))
            .addInterceptor { throw cancelled }.build()
        try {
            val failure = runCatching {
                WebDavApiClient("test-user", "test-password", client, "auth")
                    .getArchiveFileContent("http://127.0.0.1/manifest")
            }.exceptionOrNull()
            assertSame(cancelled, failure)
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun `archive transport failures preserve the original exception instance`() = runBlocking {
        val failure = IOException("synthetic archive network failure")
        val client = OkHttpClient.Builder().addInterceptor { throw failure }.build()
        try {
            val result = WebDavApiClient("test-user", "test-password", client, "auth")
                .getArchiveFileContent("http://127.0.0.1/manifest")
            assertSame(failure, result.exceptionOrNull())
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
    @Test fun `archive transport failures with an IO cause preserve the outer exception instance`() = runBlocking {
        val failure = IOException("synthetic archive network failure", IOException("original IO cause"))
        val client = OkHttpClient.Builder().addInterceptor { throw failure }.build()
        try {
            val result = WebDavApiClient("test-user", "test-password", client, "auth")
                .getArchiveFileContent("http://127.0.0.1/manifest")
            assertSame(failure, result.exceptionOrNull())
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
