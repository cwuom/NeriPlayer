package moe.ouom.neriplayer.core.player.lan.relay

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.*
import org.junit.Test

class LanNeteaseFallbackTest {
    private val first = "https://upos-test.bilivideo.com/audio.flac"
    private val mirror = "https://upos-mirror.bilivideo.cn/audio.flac"
    private val biliInfo = PlaybackAudioInfo(PlaybackAudioSource.BILIBILI, qualityKey = "hires", mimeType = "audio/flac")
    private val localInfo = PlaybackAudioInfo(PlaybackAudioSource.LOCAL, qualityKey = "original", mimeType = "audio/flac", isNeteaseLocalFallback = true)
    private fun localResult() = SongUrlResult.Success("content://host-library/allowed/42", audioInfo = localInfo, isNeteaseLocalFallback = true)

    @Test fun theHostsPermittedLocalFallbackIsOpenedBeforeTryingBili() = runBlocking {
        val calls = mutableListOf<String>()
        val result = openLanNeteaseFallback("netease", {
            calls += "local"; localResult()
        }, {
            fail("a permitted local source is already available"); null
        }, { candidate ->
            calls += "open"
            assertEquals(localResult().url, candidate.url)
            assertTrue(candidate.local)
            "host-local-stream"
        })
        assertNotNull(result)
        assertEquals("host-local-stream", result?.value)
        assertEquals(localInfo, result?.audioInfo)
        assertEquals(listOf("local", "open"), calls)
    }

    @Test fun unavailableLocalAudioUsesTrustedBiliMirrorsAndTheirActualQuality() = runBlocking {
        val calls = mutableListOf<String>()
        val opened = mutableListOf<LanNeteaseFallbackCandidate>()
        val result = openLanNeteaseFallback("netease", { calls += "local"; null }, {
            calls += "bili"
            SongUrlResult.Success(first, candidateUrls = listOf(mirror), audioInfo = biliInfo)
        }, { candidate ->
            opened += candidate
            if (candidate.url == first) throw IOException("unavailable first mirror")
            "bili-stream"
        })
        assertEquals("bili-stream", result?.value)
        assertEquals(biliInfo, result?.audioInfo)
        assertEquals(listOf("local", "bili"), calls)
        assertEquals(listOf(first, mirror), opened.map { it.url })
        assertTrue(opened.none { it.local })
    }

    @Test fun untrustedPreviewAndWrongSourceResultsNeverReachTheOpener() = runBlocking {
        val invalid = listOf(
            SongUrlResult.Success("https://untrusted.invalid/audio.flac", audioInfo = biliInfo),
            SongUrlResult.Success(first, audioInfo = biliInfo, isPreviewClip = true),
            SongUrlResult.Success(first, audioInfo = biliInfo.copy(source = PlaybackAudioSource.NETEASE)),
            SongUrlResult.Success("file:///host/private/audio.flac", audioInfo = biliInfo),
        )
        for (result in invalid) {
            assertNull(openLanNeteaseFallback("netease", { null }, { result }, { fail("unsafe fallback was opened") }))
        }
        assertNull(openLanNeteaseFallback("netease", {
            localResult().copy(url = first)
        }, { null }, { fail("remote URL was accepted as a local file") }))
    }

    @Test fun otherPlatformsDoNotResolveNeteaseFallbacks() = runBlocking {
        assertNull(openLanNeteaseFallback("youtubeMusic", {
            fail("local fallback must not run for another platform"); null
        }, {
            fail("Bili fallback must not run for another platform"); null
        }, { fail("another platform reached the fallback opener") }))
    }

    @Test fun providerAndOpenerCancellationCannotStartAnotherSource() = runBlocking {
        for (duringOpen in listOf(false, true)) {
            val failure = runCatching {
                openLanNeteaseFallback("netease", {
                    if (!duringOpen) throw CancellationException("cancel provider")
                    localResult()
                }, { fail("cancellation cannot start Bili"); null }, {
                    throw CancellationException("cancel opener")
                })
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
        }
    }

    @Test fun aFailedLocalProviderDoesNotPreventTheEnabledBiliFallback() = runBlocking {
        val failures = mutableListOf<Exception>()
        val result = openLanNeteaseFallback("netease", { throw IOException("local library unavailable") }, {
            SongUrlResult.Success(first, audioInfo = biliInfo)
        }, { "bili-stream" }, { failures += it })
        assertEquals("bili-stream", result?.value)
        assertEquals(1, failures.size)
        assertTrue(failures.single() is IOException)
    }

    @Test fun completeAlternateCandidatesKeepTheirOwnFormatAndQuality() = runBlocking {
        val previewInfo = biliInfo.copy(qualityKey = "standard", mimeType = "audio/mp4")
        val result = openLanNeteaseFallback("netease", { null }, {
            SongUrlResult.Success(first, audioInfo = previewInfo, isPreviewClip = true,
                fallbackCandidates = listOf(PlaybackUrlCandidate(mirror, audioInfo = biliInfo)))
        }, { candidate ->
            assertEquals(mirror, candidate.url)
            assertEquals("audio/flac", candidate.mimeType)
            candidate.url
        })
        assertEquals(mirror, result?.value)
        assertEquals(biliInfo, result?.audioInfo)
    }
}
