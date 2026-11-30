@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlaybackCacheKeyFactoryTest {

    @Test
    fun `versioned youtube media survives signature and CDN rotation`() {
        val first = queryUrl + "&expire=100&sig=first&n=first&pot=first"
        val refreshed = queryUrl.replace("rr1", "rr2") + "&pot=second&sig=second&expire=200&n=second"

        assertEquals(key(first), key(refreshed))
        assertFalse(key(first).contains("googlevideo"))
        assertFalse(key(first).contains("first"))
    }

    @Test
    fun `versioned HLS segment paths survive authorization refresh`() {
        val first = segmentUrl + "/playlist/index.m3u8/expire/100/sig/first"
        val refreshed = segmentUrl.replace("rr1", "rr2") + "/playlist/index.m3u8/expire/200/sig/second"

        assertEquals(key(first), key(refreshed))
        assertFalse(key(first).contains("googlevideo"))
    }

    @Test
    fun `different media versions formats segments and URL ranges stay isolated`() {
        val first = queryUrl + "&sq=4&range=0-99"
        val differentResources = listOf(
            first.replace("id=media", "id=another"),
            first.replace("itag=140", "itag=251"),
            first.replace("lmt=123456", "lmt=123457"),
            first.replace("sq=4", "sq=5"),
            first.replace("range=0-99", "range=100-199"),
            first + "&xtags=lang%3Den",
            first + "&unknown_representation=another"
        )

        differentResources.forEach { assertNotEquals(it, key(first), key(it)) }
    }

    @Test
    fun `HLS timing and segment names remain part of resource identity`() {
        val first = segmentUrl + "/begin/0/len/3750"
        val differentResources = listOf(
            first.replace("/sq/4/", "/sq/5/"),
            first.replace("/begin/0/", "/begin/3750/"),
            first.replace("/len/3750", "/len/7500"),
            first.replace("seg.ts", "init.mp4")
        )

        differentResources.forEach { assertNotEquals(it, key(first), key(it)) }
    }

    @Test
    fun `data spec ranges share a resource and explicit cache keys keep priority`() {
        val first = DataSpec.Builder().setUri(mockHttpUri(queryUrl)).setPosition(0).setLength(100).build()
        val later = first.buildUpon().setPosition(100).build()
        val custom = first.buildUpon().setKey("owned-track-key").build()

        assertEquals(factory.buildCacheKey(first), factory.buildCacheKey(later))
        assertEquals("owned-track-key", factory.buildCacheKey(custom))
    }

    @Test
    fun `non GET requests retain the original resource key`() {
        val spec = DataSpec.Builder().setUri(mockHttpUri(queryUrl))
            .setHttpMethod(DataSpec.HTTP_METHOD_POST).build()

        assertEquals(queryUrl, factory.buildCacheKey(spec))
    }

    @Test
    fun `unversioned ambiguous and non media requests retain their complete URLs`() {
        val untouched = listOf(
            queryUrl.replace("&lmt=123456", ""),
            queryUrl.replace("&id=media", ""),
            queryUrl.replace("&itag=140", ""),
            queryUrl.replace("itag=140", "itag=0"),
            queryUrl.replace("lmt=123456", "lmt=unknown"),
            queryUrl.replace("source=youtube", "source=yt_live_broadcast"),
            queryUrl + "&id=another",
            queryUrl + "&live=1",
            queryUrl + "&key=encrypted-key",
            queryUrl + "&playlist=index.m3u8",
            queryUrl.replace("audio%2Fmp4", "application%2Foctet-stream"),
            queryUrl.replace("https:", "http:"),
            queryUrl.replace("rr1.googlevideo.com", "user@rr1.googlevideo.com"),
            queryUrl.replace("rr1.googlevideo.com", "rr1.googlevideo.com:8443"),
            queryUrl.replace("rr1.googlevideo.com", "googlevideo.com.evil.example"),
            queryUrl.replace("rr1.googlevideo.com", "cdn.example.org"),
            queryUrl.replace("/videoplayback", "/api/manifest/hls_playlist"),
            queryUrl.replace("/videoplayback", "/key"),
            segmentUrl.replace("/file/seg.ts", "/file/key.bin"),
            segmentUrl.replace("/lmt/123456", "/goap/opaque-version"),
            segmentUrl.replace("/file/seg.ts", "/file/index.m3u8"),
            segmentUrl + "/orphan"
        )

        untouched.forEach { assertEquals(it, it, key(it)) }
    }

    private fun key(url: String): String = factory.buildCacheKey(
        DataSpec.Builder().setUri(mockHttpUri(url)).build()
    )

    private val factory = PlaybackCacheKeyFactory

    private val queryUrl = "https://rr1.googlevideo.com/videoplayback" +
        "?source=youtube&id=media&itag=140&lmt=123456&mime=audio%2Fmp4&clen=1234"
    private val segmentUrl = "https://rr1.googlevideo.com/videoplayback" +
        "/id/media/itag/140/lmt/123456/source/youtube/sq/4/file/seg.ts"
}
