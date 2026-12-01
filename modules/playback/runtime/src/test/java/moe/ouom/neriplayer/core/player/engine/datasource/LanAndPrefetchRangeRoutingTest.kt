@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.youtube.auth.YouTubeAuthRepository
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanAndPrefetchRangeRoutingTest {
    @Test fun lanRelayPreservesItsWholeEntityRangeWithoutForwardingPlatformCredentials() {
        val request = requestFor(relay = true)
        assertEquals("bytes=0-", request.header("Range"))
        assertNull(request.header("Cookie"))
        assertEquals("https://music.youtube.com", request.header("Origin"))
    }

    @Test fun ordinaryPrefetchLetsMedia3DeriveItsRangeWithoutForwardingPlatformCredentials() {
        val request = requestFor(relay = false)
        assertEquals("bytes=0-1048575", request.header("Range"))
        assertNull(request.header("Cookie"))
        assertEquals("https://music.youtube.com", request.header("Origin"))
    }

    private fun requestFor(relay: Boolean): Request {
        val cookies = mock(BiliCookieRepository::class.java).also {
            `when`(it.cookieFlow).thenReturn(MutableStateFlow(emptyMap()))
        }
        val auth = mock(YouTubeAuthRepository::class.java).also {
            `when`(it.authFlow).thenReturn(MutableStateFlow(YouTubeAuthBundle()))
        }
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("data".toResponseBody("audio/webm".toMediaType())).build()
        }.build()
        val factory = ConditionalHttpDataSourceFactory(OkHttpDataSource.Factory(client), cookies, auth)
        val source = if (relay) factory.forLanRelay(client).createDataSource()
            else factory.forMediaPrefetch(client).createDataSource()
        try {
            source.open(DataSpec.Builder()
                .setUri(Uri.parse("https://rr1---sn-example.googlevideo.com/videoplayback?source=youtube&clen=4"))
                .setHttpRequestHeaders(mapOf("Range" to "bytes=0-", "Cookie" to "SID=synthetic"))
                .build())
            return requests.single()
        } finally {
            source.close()
            factory.close()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
