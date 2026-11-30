@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class YouTubePlaybackRangeProxyTest {
    private val server = MockWebServer()
    private lateinit var client: OkHttpClient
    private lateinit var source: ResumableChunkedHttpDataSource
    private val uri = Uri.parse("http://rr1---sn-example.googlevideo.com/videoplayback?source=youtube")

    @Before
    fun start() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        server.start(loopback, 0)
        client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(loopback, server.port)))
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        source = ResumableChunkedHttpDataSource(OkHttpDataSource.Factory(client), { it })
    }

    @After
    fun stop() {
        source.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.close()
    }

    @Test
    fun partialContentLengthDoesNotTruncateAnUnknownLengthResource() {
        server.enqueue(partial("bytes 0-2/*", "abc"))
        server.enqueue(partial("bytes 3-5/*", "def"))
        server.enqueue(unsatisfied("bytes */6"))

        val opened = source.open(httpGet(uri))
        assertEquals("abcdef", source.readToEnd().decodeToString())
        assertEquals(C.LENGTH_UNSET.toLong(), opened)
        assertEquals(listOf(0L, 3L, 6L), List(3) { nextStart() })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun seekingPastThePartialContentLengthStillReadsTheRequestedBytes() {
        server.enqueue(partial("bytes 4-6/*", "efg"))
        server.enqueue(partial("bytes 7-9/*", "hij"))
        server.enqueue(unsatisfied("bytes */10"))

        val opened = source.open(httpGet(uri, position = 4L))
        assertEquals("efghij", source.readToEnd().decodeToString())
        assertEquals(C.LENGTH_UNSET.toLong(), opened)
        assertEquals(listOf(4L, 7L, 10L), List(3) { nextStart() })
    }

    @Test
    fun aTrustedQueryLengthStillBoundsPartialResponses() {
        server.enqueue(partial("bytes 0-2/*", "abc"))
        server.enqueue(partial("bytes 3-5/*", "def"))
        val knownLength = uri.buildUpon().appendQueryParameter("clen", "6").build()

        assertEquals(6L, source.open(httpGet(knownLength)))
        assertEquals("abcdef", source.readToEnd().decodeToString())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aBoundedRequestStopsAtItsOwnLengthAcrossPartialResponses() {
        server.enqueue(partial("bytes 0-2/*", "abc"))
        server.enqueue(partial("bytes 3-5/*", "def"))

        assertEquals(5L, source.open(httpGet(uri, length = 5L)))
        assertEquals("abcde", source.readToEnd().decodeToString())
        assertEquals(2, server.requestCount)
    }

    private fun partial(range: String, body: String) = MockResponse.Builder()
        .code(206).addHeader("Content-Range", range).body(body).build()

    private fun unsatisfied(range: String) = MockResponse.Builder()
        .code(416).addHeader("Content-Range", range).body("range unavailable").build()

    private fun nextStart(): Long = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        .headers.values("Range").single().substringAfter('=').substringBefore('-').toLong()
}
