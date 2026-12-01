package moe.ouom.neriplayer.data.model.lan

import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanArtworkReferenceTest {
    @Test fun publicProviderCoversSurviveSharing() {
        val references = listOf(
            "netease" to "https://p1.music.126.net/cover.jpg",
            "bilibili" to "https://i0.hdslb.com/bfs/archive/cover.jpg@192w_108h_1c.webp",
            "bilibili" to "https://p1.biliimg.com/cover.png@128w_128h_1c.webp",
            "youtubeMusic" to "https://i.ytimg.com/vi/OvLE3VQ18UY/hqdefault.jpg",
            "youtubeMusic" to "https://lh3.googleusercontent.com/abc123=w226-h226-l90-rj",
            "youtubeMusic" to "https://yt3.ggpht.com/avatar=s88"
        )
        for ((channel, url) in references) assertEquals(url, lanSharedCoverUrl(track(channel, url)))
    }

    @Test fun neteaseNumericThumbnailDimensionsRemainAvailable() {
        for (size in listOf("300y300", "1024y1024")) {
            val url = "https://p1.music.126.net/cover.jpg?param=$size"
            assertEquals(url, lanSharedCoverUrl(track("netease", url)))
        }
    }

    @Test fun publicProviderHttpCoversUpgradeToHttps() {
        val references = listOf(
            "netease" to "http://p1.music.126.net/cover.jpg?param=300y300",
            "bilibili" to "http://i0.hdslb.com/bfs/archive/cover.jpg"
        )
        for ((channel, url) in references) {
            assertEquals(url.replaceFirst("http:", "https:"), lanSharedCoverUrl(track(channel, url)))
        }
    }

    @Test fun publicProviderProtocolRelativeCoversUseHttps() {
        val url = "//i0.hdslb.com/bfs/archive/cover.jpg"
        assertEquals("https://i0.hdslb.com/bfs/archive/cover.jpg", lanSharedCoverUrl(track("bilibili", url)))
    }

    @Test fun localServerAndMismatchedProviderReferencesAreRejected() {
        val references = listOf(
            "local" to "https://p1.music.126.net/cover.jpg",
            "subsonic" to "https://p1.music.126.net/cover.jpg",
            "netease" to "file:///storage/emulated/0/Music/cover.jpg",
            "netease" to "content://media/external/images/12",
            "netease" to "/storage/emulated/0/Music/cover.jpg",
            "netease" to "https://192.168.1.4/cover.jpg",
            "netease" to "https://127.0.0.1/cover.jpg",
            "netease" to "https://neri-server.invalid/v1/profile/cover/id",
            "netease" to "https://i0.hdslb.com/cover.jpg",
            "bilibili" to "https://p1.music.126.net/cover.jpg",
            "youtubeMusic" to "https://example.com/cover.jpg"
        )
        for ((channel, url) in references) assertNull(url, lanSharedCoverUrl(track(channel, url)))
    }

    @Test fun credentialsSignedQueriesAndFragmentsAreRejected() {
        val references = listOf(
            "netease" to "https://user:secret@p1.music.126.net/cover.jpg",
            "netease" to "https://@p1.music.126.net/cover.jpg",
            "netease" to "https://p1.music.126.net/cover.jpg#private",
            "netease" to "https://p1.music.126.net/cover.jpg#",
            "netease" to "https://p1.music.126.net/cover.jpg?token=secret",
            "netease" to "https://p1.music.126.net/cover.jpg?param=300y300&token=secret",
            "netease" to "https://p1.music.126.net/cover.jpg?param=300y300&param=1024y1024",
            "netease" to "https://p1.music.126.net/cover.jpg?param=secret",
            "bilibili" to "https://i0.hdslb.com/cover.jpg?auth_key=secret",
            "youtubeMusic" to "https://i.ytimg.com/vi/id/hqdefault.jpg?signature=secret",
            "youtubeMusic" to "https://lh3.googleusercontent.com/cover?access_token=secret"
        )
        for ((channel, url) in references) assertNull(url, lanSharedCoverUrl(track(channel, url)))
    }

    @Test fun authorityTricksAndNonHttpsReferencesAreRejected() {
        val references = listOf(
            "http://private.example/cover.jpg",
            "//private.example/cover.jpg",
            "https://p1.music.126.net.evil.example/cover.jpg",
            "https://evilmusic.126.net/cover.jpg",
            "https://p1.music.126.net:8443/cover.jpg",
            "https://p1.music.126.net./cover.jpg",
            "https://p1.music.126.net\\@127.0.0.1/cover.jpg"
        )
        for (url in references) assertNull(url, lanSharedCoverUrl(track("netease", url)))
    }

    @Test fun providerAudioAndOtherNonImageResourcesAreRejected() {
        val references = listOf(
            "netease" to "https://m701.music.126.net/song.flac",
            "bilibili" to "https://aisubtitle.hdslb.com/bfs/subtitle/zh.json",
            "youtubeMusic" to "https://i.ytimg.com/api/player",
            "youtubeMusic" to "https://lh3.googleusercontent.com/private/song.mp3"
        )
        for ((channel, url) in references) assertNull(url, lanSharedCoverUrl(track(channel, url)))
    }

    @Test fun missingMalformedAndOverlongReferencesAreRejected() {
        for (url in listOf(null, "", " ", "https://p1.music.126.net/cover.jpg\n", "not a URL")) {
            assertNull(url, lanSharedCoverUrl(track("netease", url)))
        }
        val prefix = "https://p1.music.126.net/"
        val suffix = ".jpg"
        val maximumPath = "a".repeat(2048 - prefix.length - suffix.length)
        val maximum = prefix + maximumPath + suffix
        assertEquals(maximum, lanSharedCoverUrl(track("netease", maximum)))
        assertNull(lanSharedCoverUrl(track("netease", prefix + maximumPath + "a" + suffix)))
    }

    private fun track(channel: String, cover: String?) = ListenTogetherTrack(
        stableKey = "$channel:1", channelId = channel, audioId = "1", name = "Song", artist = "Artist", coverUrl = cover
    )
}
