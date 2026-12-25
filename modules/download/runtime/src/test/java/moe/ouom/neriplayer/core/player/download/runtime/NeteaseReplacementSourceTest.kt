package moe.ouom.neriplayer.core.player.download.runtime

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NeteaseReplacementSourceTest {
    private fun resolve(songMs: Long = 200_000, found: SongUrlResult.Success?): ResolvedDownloadSource? = runBlocking {
        resolveNeteaseReplacement(SongItem(1, "n", "a", "b", 0, songMs, null), "high") { _, quality ->
            assertEquals("high", quality)
            found
        }
    }

    private fun video(durationMs: Long? = 200_000, mimeType: String? = "audio/mp4") = SongUrlResult.Success(
        url = "https://a/1.m4s", candidateUrls = listOf("https://a/1.m4s", "https://b/1.m4s"),
        durationMs = durationMs, mimeType = mimeType, cacheKeyOverride = "bili-auto-BV1-2-30280"
    )

    @Test
    fun `the video keeps its other servers and is recognised when the download resumes`() {
        val source = checkNotNull(resolve(found = video()))
        assertEquals("https://a/1.m4s", source.url)
        assertEquals(listOf("https://b/1.m4s"), source.candidateUrls)
        assertEquals("bili-auto-BV1-2-30280", source.contentId)
        assertEquals("m4a", source.fileExtensionHint)
        assertEquals(200_000L, source.durationMs)
        assertEquals("needs the headers of the video site", true, source.fromBili)
    }

    @Test
    fun `the video site gets its own headers and nobody else does`() {
        val credentials = object : DownloadCredentials {
            override fun biliCookies() = mapOf("SESSDATA" to "synthetic")
            override fun youtubeAuth(): YouTubeAuthBundle = error("not a YouTube song")
        }
        val song = SongItem(1, "n", "a", "b", 0, 200_000, null)
        val source = ResolvedDownloadSource("https://cdn.bilivideo.com/1.m4s", fromBili = true)
        val video = buildDownloadRequest(song, source) { credentials }
        assertEquals("https://www.bilibili.com", video.header("Referer"))
        assertEquals("SESSDATA=synthetic", video.header("Cookie"))
        val platform = buildDownloadRequest(song, source.copy(url = "https://m701.music.126.net/1.flac", fromBili = false)) { credentials }
        assertNull(platform.header("Referer"))
        assertNull(platform.header("Cookie"))
    }

    @Test
    fun `nothing found or the switch is off`() = assertNull(resolve(found = null))

    @Test
    fun `clips, compilations and streams with a picture are not saved as the song`() {
        assertNull(resolve(found = video(durationMs = 60_000)))
        assertNull(resolve(found = video(durationMs = 3_600_000)))
        assertNull(resolve(found = video(mimeType = "video/mp4")))
        assertNotNull("a few seconds of intro are fine", resolve(found = video(durationMs = 215_000)))
    }

    @Test
    fun `a missing length does not block the download`() {
        assertNotNull(resolve(songMs = 0, found = video()))
        assertNotNull(resolve(found = video(durationMs = null, mimeType = null)))
    }
}
