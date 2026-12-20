package moe.ouom.neriplayer.platform.autoeq

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoEqRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val requests = mutableListOf<Request>()
    private val index = "- [Test 4+2](./A/in-ear/Test%204+2) by A"
    private val profile = "Preamp: -3.3 dB\nFilter 1: ON LSC Fc 105 Hz Gain 0.5 dB Q 0.70"
    private var body = index
    private var status = 200
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        if (status == 0) throw IOException("offline")
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message("fixture").header("ETag", "W/\"v1\"")
            .body(body.toResponseBody()).build()
    }.build()
    private val repository get() = AutoEqRepository(client, folder.root)

    @After
    fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun expire() {
        val old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(8)
        folder.root.listFiles()!!.forEach { assertTrue(it.setLastModified(old)) }
    }

    @Test
    fun downloadOnlySelectedProfileAndReuseBothFilesOffline() = runTest {
        val entry = repository.index().single().single()
        assertEquals("https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/INDEX.md",
            requests.single().url.toString())
        assertNull(requests.single().header("If-None-Match"))
        body = profile
        val eq = repository.preset(entry).single()
        assertEquals(-3.3f, eq.preampDb)
        assertEquals(105f, eq.bands.single().frequencyHz)
        assertTrue(requests.last().url.encodedPath.endsWith("/Test%204+2/Test%204+2%20ParametricEQ.txt"))
        status = 0
        val saved = repository.index().single().single()
        assertEquals(eq, repository.preset(saved).single())
        assertEquals(2, requests.size)
    }

    @Test
    fun revalidatePresetEvenWhenIndexReturnsNotModified() = runTest {
        val entry = repository.index().single().single()
        body = profile
        repository.preset(entry).single()
        expire()
        status = 304
        assertEquals("Test 4+2", repository.index().single().single().name)
        assertEquals("W/\"v1\"", requests.last().header("If-None-Match"))
        repository.index().single()
        assertEquals(3, requests.size)
        status = 200
        body = profile.replace("-3.3", "-4.5")
        assertEquals(listOf(-3.3f, -4.5f), repository.preset(entry).toList().map { it.preampDb })
        assertEquals("W/\"v1\"", requests.last().header("If-None-Match"))
        assertEquals(-4.5f, repository.preset(entry).single().preampDb)
        assertEquals(4, requests.size)
    }

    @Test
    fun failedRefreshKeepsGoodDataAndCanRetry() = runTest {
        repository.index().single()
        expire()
        for (code in listOf(0, 503, 200)) {
            status = code
            body = "<html>Bad gateway</html>"
            assertEquals("Test 4+2", repository.index().single().single().name)
        }
        body = index.replace("Test", "New")
        assertEquals(listOf("Test 4+2", "New 4+2"), repository.index().toList().map { it.single().name })
        assertEquals("New 4+2", repository.index().single().single().name)
        assertEquals(5, requests.size)
    }

    @Test
    fun invalidOrPartialPresetDoesNotReplaceCache() = runTest {
        val entry = repository.index().single().single()
        for (invalid in listOf("GraphicEQ: 20 2; 40 1", profile + "\nFilter 2: ON BAD",
            profile.replace("-3.3", "oops"), profile.replace("0.70", "bad"), profile.replace("105", "-5"))) {
            body = invalid
            val error = runCatching { repository.preset(entry).single() }.exceptionOrNull()
            assertTrue("Unexpected result for $invalid", error is IOException)
        }
        body = profile
        val eq = repository.preset(entry).single()
        expire()
        body = ""
        assertEquals(eq, repository.preset(entry).single())
    }

    @Test
    fun firstLoadFailureDoesNotPoisonCache() = runTest {
        status = 502
        assertTrue(runCatching { repository.index().single() }.exceptionOrNull() is IOException)
        status = 200
        assertEquals("Test 4+2", repository.index().single().single().name)
    }
}
