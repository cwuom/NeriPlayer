package moe.ouom.neriplayer.core.player.download.source

import moe.ouom.neriplayer.core.player.download.ResolvedDownloadSource
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AudioDownloadSourceResolverQualityTest {
    @Test
    fun `raw server audio MIME types retain their actual containers`() {
        assertEquals("wav", AudioDownloadSourceResolver.mimeToExt("audio/wav"))
        assertEquals("wav", AudioDownloadSourceResolver.mimeToExt("audio/x-wav"))
        assertEquals("aiff", AudioDownloadSourceResolver.mimeToExt("audio/aiff"))
        assertEquals("m4a", AudioDownloadSourceResolver.mimeToExt("audio/mp4"))
    }

    @Test
    fun `netease download tries lower quality before declaring source unavailable`() = runBlocking {
        val requested = mutableListOf<String>()
        val source = ResolvedDownloadSource(url = "https://example.com/song.mp3")

        val resolved = AudioDownloadSourceResolver.resolveNeteaseWithLookups(
            songId = 42L,
            preferredQuality = "lossless",
            eapiLookup = { _, quality ->
                requested += "eapi:$quality"
                if (quality == "standard") AudioDownloadSourceResolver.NeteaseDownloadLookup.Resolved(source)
                else AudioDownloadSourceResolver.NeteaseDownloadLookup.ExplicitlyUnavailable
            },
            weapiLookup = { _, bitrate ->
                requested += "weapi:$bitrate"
                AudioDownloadSourceResolver.NeteaseDownloadLookup.Missing
            }
        )

        assertEquals(source, resolved)
        assertEquals(
            listOf(
                "eapi:lossless", "weapi:1411200",
                "eapi:exhigh", "weapi:320000",
                "eapi:standard"
            ),
            requested
        )
    }

    @Test
    fun `netease download uses the weapi source when eapi misses`() = runBlocking {
        val source = ResolvedDownloadSource(url = "https://example.com/weapi.mp3")

        val resolved = AudioDownloadSourceResolver.resolveNeteaseWithLookups(
            songId = 42L,
            preferredQuality = "standard",
            eapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.PreviewOnly },
            weapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.Resolved(source) }
        )

        assertEquals(source, resolved)
    }

    @Test
    fun `netease download does not repeat qualities below standard`() = runBlocking {
        val requested = mutableListOf<String>()
        val resolved = AudioDownloadSourceResolver.resolveNeteaseWithLookups(
            songId = 42L,
            preferredQuality = "standard",
            eapiLookup = { _, quality ->
                requested += quality
                AudioDownloadSourceResolver.NeteaseDownloadLookup.Missing
            },
            weapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.Missing }
        )
        assertEquals(null, resolved)
        assertEquals(listOf("standard"), requested)
    }

    @Test
    fun `netease download remains unavailable when every quality is denied`() {
        val error = assertThrows(DownloadSourceUnavailableException::class.java) {
            runBlocking {
                AudioDownloadSourceResolver.resolveNeteaseWithLookups(
                    songId = 42L,
                    preferredQuality = "exhigh",
                    eapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.ExplicitlyUnavailable },
                    weapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.Missing }
                )
            }
        }
        assertEquals(DownloadFailureReason.SOURCE_UNAVAILABLE, error.failureReason)
    }

    @Test
    fun `netease preview clip at any quality reports a preview only failure`() {
        val error = assertThrows(DownloadSourceUnavailableException::class.java) {
            runBlocking {
                AudioDownloadSourceResolver.resolveNeteaseWithLookups(
                    songId = 42L,
                    preferredQuality = "lossless",
                    eapiLookup = { _, quality ->
                        if (quality == "exhigh") AudioDownloadSourceResolver.NeteaseDownloadLookup.PreviewOnly
                        else AudioDownloadSourceResolver.NeteaseDownloadLookup.ExplicitlyUnavailable
                    },
                    weapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.Missing }
                )
            }
        }
        assertEquals(DownloadFailureReason.PREVIEW_ONLY, error.failureReason)
    }

    @Test
    fun `netease preview clip alone stops automatic retries`() {
        val error = assertThrows(DownloadSourceUnavailableException::class.java) {
            runBlocking {
                AudioDownloadSourceResolver.resolveNeteaseWithLookups(
                    songId = 42L,
                    preferredQuality = "standard",
                    eapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.PreviewOnly },
                    weapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.Missing }
                )
            }
        }
        assertEquals(DownloadFailureReason.PREVIEW_ONLY, error.failureReason)
    }

    /** #897：会员歌曲对非会员不给地址也不给试听，要提示需要会员，而不是"可能没有版权" */
    @Test
    fun `netease vip only song reports a purchase failure instead of a missing license`() {
        val error = assertThrows(DownloadSourceUnavailableException::class.java) {
            runBlocking {
                AudioDownloadSourceResolver.resolveNeteaseWithLookups(
                    songId = 531786028L,
                    preferredQuality = "exhigh",
                    eapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.RequiresPurchase },
                    weapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.ExplicitlyUnavailable }
                )
            }
        }
        assertEquals(DownloadFailureReason.REQUIRES_PURCHASE, error.failureReason)
    }

    @Test
    fun `netease preview clip outranks a purchase refusal`() {
        val error = assertThrows(DownloadSourceUnavailableException::class.java) {
            runBlocking {
                AudioDownloadSourceResolver.resolveNeteaseWithLookups(
                    songId = 42L,
                    preferredQuality = "standard",
                    eapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.RequiresPurchase },
                    weapiLookup = { _, _ -> AudioDownloadSourceResolver.NeteaseDownloadLookup.PreviewOnly }
                )
            }
        }
        assertEquals(DownloadFailureReason.PREVIEW_ONLY, error.failureReason)
    }
}
