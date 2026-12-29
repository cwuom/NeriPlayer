package moe.ouom.neriplayer.core.player.media

import android.content.Context
import android.net.Uri
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic

class PlaybackMediaItemFactoryTest {
    private val context = mock(Context::class.java)

    @Test
    fun `PlayerManager source predicates retain media owner classification`() {
        assertTrue(PlayerManager.isYouTubeMusicTrack(song(mediaUri = "https://youtu.be/video")))
        assertTrue(PlayerManager.isBiliTrack(song(album = "Bilibili|123|video")))
        assertFalse(PlayerManager.isBiliTrack(song()))
    }

    @Test
    fun `cache key selects source namespace and only reads its quality`() {
        val qualityReads = mutableListOf<String>()
        val youtube = song(channelId = ListenTogetherChannels.YOUTUBE_MUSIC, audioId = "video")
        val bili = song(channelId = ListenTogetherChannels.BILIBILI, audioId = "12", subAudioId = "34")
        val netease = song(id = 321L)
        val local = song(localFilePath = "/storage/emulated/0/song.flac")

        assertEquals(
            "ytmusic-video-high-stable-m4a",
            key(youtube, qualityReads, youtubeQualityOverride = "high")
        )
        assertTrue(qualityReads.isEmpty())
        assertEquals("bili-12-34-lossless", key(bili, qualityReads))
        assertEquals(listOf("bili"), qualityReads)
        assertEquals("netease-321-exhigh-fallback-v1", key(netease, qualityReads))
        assertEquals(listOf("bili", "netease"), qualityReads)
        assertTrue(key(local, qualityReads).startsWith("local-"))
        assertEquals(listOf("bili", "netease"), qualityReads)
    }

    @Test
    fun `a key belongs to a song only when it plays from its own platform`() {
        val youtube = song(channelId = ListenTogetherChannels.YOUTUBE_MUSIC, audioId = "video")
        val bili = song(channelId = ListenTogetherChannels.BILIBILI, audioId = "12", subAudioId = "34")
        val netease = song(id = 321L)
        fun own(song: SongItem, key: String) = PlaybackMediaItemFactory.isOwnPlatformKey(song, key)

        assertTrue(own(youtube, "ytmusic-video-high-stable-m4a"))
        assertTrue(own(bili, "bili-12-34-lossless"))
        assertTrue(own(netease, "netease-321-exhigh-fallback-v1"))
        assertFalse(own(youtube, "ytmusic-video2-high"))
        assertFalse(own(bili, "bili-12-345-high"))
        assertFalse(own(netease, "netease-3210-exhigh"))
        assertFalse(own(netease, "bili-auto-BV1-2-id-30280"))
        assertFalse(own(netease, "netease-preview-v1-321-exhigh"))
        assertFalse(own(song(mediaUri = "neri-server://9e8a8fc4-1e35-4b5a-884d-8bb2423cc791/song/dHJhY2s"), "netease-0-high"))
    }

    @Test
    fun `a radio station is not taken for a song of another platform`() {
        val qualityReads = mutableListOf<String>()
        val station = ServerRadioRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "one").toSong("Night", "radio.test", null)
        assertEquals("subsonic:radio:9e8a8fc4-1e35-4b5a-884d-8bb2423cc791:b25l", key(station, qualityReads))
        assertTrue(qualityReads.isEmpty())
        assertFalse(PlaybackMediaItemFactory.isOwnPlatformKey(station, "netease-${station.id}-exhigh"))
    }

    @Test
    fun `youtube and bili metadata fallback keep stable cache identities`() {
        val qualityReads = mutableListOf<String>()
        assertEquals(
            "ytmusic-video-very_high",
            key(song(mediaUri = "https://music.youtube.com/watch?v=video"), qualityReads)
        )
        assertEquals(
            "bili-8-123-lossless",
            key(song(id = 8L, album = "Bilibili|123|video"), qualityReads)
        )
        assertTrue(key(song(id = 8L, album = "Bilibili"), qualityReads).matches(Regex("bili-8-n[0-9a-f]{16}-lossless")))
        assertEquals(listOf("youtube", "bili", "bili"), qualityReads)
    }

    @Test
    fun `bilibili songs without a part share a key only when they lead to the same part`() {
        val whole = song(id = 170001L, album = "Bilibili", channelId = ListenTogetherChannels.BILIBILI, audioId = "170001")
        val others = listOf(
            whole.copy(name = "Chorus"), whole.copy(audioId = null), whole.copy(album = "Bilibili||BV1xx411c7mD"),
            // 无效的分 P 号等于没写
            whole.copy(name = "Ending", subAudioId = "0"), whole.copy(name = "Encore", subAudioId = "0")
        )
        val shown = SongLabels.remember(whole, whole.copy(name = "Renamed by a mod", artist = "Band"))

        assertEquals(6, (others + whole).map { key(it, mutableListOf()) }.distinct().size)
        assertEquals(key(whole, mutableListOf()), key(shown, mutableListOf()))
        assertEquals(key(whole, mutableListOf()), key(whole.copy(customName = "My name", durationMs = 1L), mutableListOf()))
    }

    @Test
    fun `the key of older versions still belongs to a bilibili song without a part`() {
        val whole = song(id = 8L, album = "Bilibili")
        val own = key(whole, mutableListOf())
        fun own(song: SongItem, key: String) = PlaybackMediaItemFactory.isOwnPlatformKey(song, key)

        assertEquals("bili-8-lossless", PlaybackMediaItemFactory.sharedBiliKey(whole, own))
        assertTrue(own(whole, own))
        assertTrue(own(whole, "bili-8-high"))
        assertFalse(own(whole.copy(name = "Chorus"), own))
        assertFalse(own(whole, "bili-80-high"))
        val invalid = whole.copy(subAudioId = "0")
        assertEquals("bili-8-0-lossless", PlaybackMediaItemFactory.sharedBiliKey(invalid, key(invalid, mutableListOf())))

        val named = song(id = 8L, album = "Bilibili|123|video")
        assertEquals(null, PlaybackMediaItemFactory.sharedBiliKey(named, "bili-8-123-high"))
        assertEquals(null, PlaybackMediaItemFactory.sharedBiliKey(song(), "netease-1-high"))
    }

    @Test
    fun `quality normalization and cache namespaces stay separate`() {
        assertEquals("netease-9-exhigh", PlaybackMediaItemFactory.neteaseCacheKey(9L, "  ", false))
        assertEquals(
            "netease-9-exhigh-fallback-v1",
            PlaybackMediaItemFactory.neteaseCacheKey(9L, " ExHiGh ", true)
        )
        assertEquals("netease-preview-v1-9-exhigh", PlaybackMediaItemFactory.neteasePreviewCacheKey(9L, ""))
        assertEquals("ytmusic-video-high", PlaybackMediaItemFactory.youtubeCacheKey("video", "high", false))
    }

    @Test
    fun `media item strips transport fragment and keeps cache key only for remote media`() {
        val remoteUrl = "https://cdn.example.org/audio.m4a"
        val remoteWithQuality = "$remoteUrl#neriplayer-ltw-quality=netease:high"
        val localUrl = "content://provider.example/document/audio"
        val remoteUri = mock(Uri::class.java)
        val localUri = mock(Uri::class.java)
        `when`(remoteUri.path).thenReturn("/audio.m4a")
        `when`(localUri.path).thenReturn("/document/audio")
        mockStatic(Uri::class.java).use { uris ->
            uris.`when`<Uri> { Uri.parse(remoteUrl) }.thenReturn(remoteUri)
            uris.`when`<Uri> { Uri.parse(localUrl) }.thenReturn(localUri)

            var cacheKeyReads = 0
            val remoteItem = PlaybackMediaItemFactory.mediaItem(
                song(mediaUri = remoteUrl), remoteWithQuality, "remote-key", "audio/mp4"
            ) { cacheKeyReads++; "safe-key" }
            val localItem = PlaybackMediaItemFactory.mediaItem(
                song(mediaUri = localUrl), localUrl, "local-key", null
            ) { cacheKeyReads++; "unneeded-key" }

            assertEquals(remoteUri, remoteItem.localConfiguration?.uri)
            assertEquals("safe-key", remoteItem.localConfiguration?.customCacheKey)
            assertEquals("audio/mp4", remoteItem.localConfiguration?.mimeType)
            assertEquals(localUri, localItem.localConfiguration?.uri)
            assertEquals(null, localItem.localConfiguration?.customCacheKey)
            assertEquals(1, cacheKeyReads)
            assertFalse(remoteItem.mediaId.isBlank())
        }
    }

    @Test
    fun `all local media URL forms bypass custom cache key`() {
        var cacheKeyReads = 0
        val urls = listOf(
            "file:///music/audio.m4a",
            "content://provider.example/audio",
            "android.resource://app/raw/audio",
            "/music/audio.m4a"
        )
        val parsed = urls.associateWith { mock(Uri::class.java) }
        mockStatic(Uri::class.java).use { uris ->
            parsed.forEach { (url, uri) -> uris.`when`<Uri> { Uri.parse(url) }.thenReturn(uri) }

            urls.forEach { url ->
                val item = PlaybackMediaItemFactory.mediaItem(
                    song(), url, "local-key", null
                ) { cacheKeyReads++; "should-not-be-used" }
                assertEquals(null, item.localConfiguration?.customCacheKey)
            }
        }
        assertEquals(0, cacheKeyReads)
    }

    @Test
    fun `FLAC item keeps remote cache key and declared mime type`() {
        val url = "https://cdn.example.org/audio.flac"
        val uri = mock(Uri::class.java)
        `when`(uri.path).thenReturn("/audio.flac")
        `when`(uri.host).thenReturn("cdn.example.org")
        mockStatic(Uri::class.java).use { uris ->
            uris.`when`<Uri> { Uri.parse(url) }.thenReturn(uri)

            val item = PlaybackMediaItemFactory.mediaItem(
                song(mediaUri = url), url, "flac-key", "audio/flac"
            ) { "flac-key" }

            assertEquals("flac-key", item.localConfiguration?.customCacheKey)
            assertEquals("audio/flac", item.localConfiguration?.mimeType)

            `when`(uri.host).thenReturn(null)
            val itemWithoutOptionalMetadata = PlaybackMediaItemFactory.mediaItem(
                song(mediaUri = url), url, "flac-key", null
            ) { null }
            assertEquals(null, itemWithoutOptionalMetadata.localConfiguration?.mimeType)
            assertEquals(null, itemWithoutOptionalMetadata.localConfiguration?.customCacheKey)
        }
    }

    private fun key(
        song: SongItem,
        qualityReads: MutableList<String>,
        youtubeQualityOverride: String? = null
    ): String = PlaybackMediaItemFactory.cacheKey(
        song = song,
        context = context,
        youtubeQualityOverride = youtubeQualityOverride,
        youtubePreferM4a = youtubeQualityOverride != null,
        neteaseFallbackEnabled = { true },
        youtubeQuality = { qualityReads += "youtube"; "very_high" },
        biliQuality = { qualityReads += "bili"; "lossless" },
        neteaseQuality = { qualityReads += "netease"; "exhigh" }
    )

    private fun song(
        id: Long = 1L,
        album: String = "album",
        mediaUri: String? = null,
        localFilePath: String? = null,
        channelId: String? = null,
        audioId: String? = null,
        subAudioId: String? = null
    ) = SongItem(
        id = id,
        name = "song",
        artist = "artist",
        album = album,
        albumId = 1L,
        durationMs = 60_000L,
        coverUrl = null,
        mediaUri = mediaUri,
        localFilePath = localFilePath,
        channelId = channelId,
        audioId = audioId,
        subAudioId = subAudioId
    )
}
