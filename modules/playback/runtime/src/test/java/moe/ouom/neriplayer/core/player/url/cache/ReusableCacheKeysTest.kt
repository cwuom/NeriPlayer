package moe.ouom.neriplayer.core.player.url.cache

import android.app.Application
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class ReusableCacheKeysTest {
    private val preferences = PlayerPreferencesOwner()
    /** 模组自己起的档位，为空时和网易云用同一档 */
    private var levelOfMod: String? = null
    private val quality = mock(TrafficAwarePlaybackQuality::class.java) { call ->
        if (call.method.name == "effectiveQualityFor") levelOfMod ?: "standard" else RETURNS_DEFAULTS.answer(call)
    }.also {
        `when`(it.effectiveNeteaseQuality()).thenReturn("standard")
        `when`(it.effectiveBiliQuality()).thenReturn("low")
        `when`(it.effectiveYouTubeQuality()).thenReturn("medium")
    }
    private val items = PlaybackMediaItems(
        engine = mock(PlayerEngineHandles::class.java).also {
            `when`(it.application).thenReturn(mock(Application::class.java))
        },
        playerPreferences = preferences,
        trafficAwarePlaybackQuality = quality,
        playbackCacheDescriptors = mock(PlaybackCacheDescriptors::class.java)
    )

    @Test
    fun `turning source fallback on or off still finds the same netease audio`() {
        val song = song(id = 7L)
        assertEquals(listOf("netease-7-standard-fallback-v1"), keys(song, items.computeCacheKey(song)))

        preferences.updateQuality { it.copy(neteaseAutoSourceSwitchEnabled = true) }

        assertEquals("netease-7-standard-fallback-v1", items.computeCacheKey(song))
        assertEquals(listOf("netease-7-standard"), keys(song, items.computeCacheKey(song)))
    }

    @Test
    fun `the other chosen quality comes after the selected one`() {
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.NETEASE, "standard", false)).thenReturn(listOf("lossless"))

        assertEquals(
            listOf("netease-7-standard-fallback-v1", "netease-7-lossless", "netease-7-lossless-fallback-v1"),
            keys(song(id = 7L), "netease-7-standard")
        )
    }

    @Test
    fun `bilibili varies by quality and youtube also finds the m4a kept by a retry`() {
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.BILIBILI, "low", false)).thenReturn(listOf("hires"))
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.YOUTUBE_MUSIC, "medium", false)).thenReturn(listOf("very_high"))
        val bili = song(id = 9L, album = "${SongSourceTags.BILIBILI}|42")
        val youtube = song(id = 11L).copy(channelId = ListenTogetherChannels.YOUTUBE_MUSIC, audioId = "abc-def_123")

        assertEquals(listOf("bili-9-42-hires"), keys(bili, "bili-9-42-low"))
        val prefix = "ytmusic-abc-def_123"
        assertEquals(
            listOf("$prefix-medium-stable-m4a", "$prefix-very_high", "$prefix-very_high-stable-m4a"),
            keys(youtube, "$prefix-medium")
        )
    }

    @Test
    fun `a bilibili song without a part also finds what older versions kept for the video`() {
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.BILIBILI, "low", false)).thenReturn(listOf("hires"))
        val song = song(id = 9L, album = SongSourceTags.BILIBILI)
        val primary = items.computeCacheKey(song)

        assertEquals(
            listOf("bili-9-low", primary.replace("-low", "-hires"), "bili-9-hires"),
            keys(song, primary)
        )
    }

    @Test
    fun `a song of a mod finds its own other quality and never the keys of a platform`() {
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.NETEASE, "standard", false)).thenReturn(listOf("hires"))
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.MOD, "standard", false)).thenReturn(listOf("lossless"))
        val ref = ModSongRef("com.example.demo", "1")
        val song = song(ref.numericId).copy(channelId = ModSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)

        assertEquals(ref.cacheKey("standard"), items.computeCacheKey(song))
        assertEquals(listOf(ref.cacheKey("lossless")), keys(song, items.computeCacheKey(song)))
    }

    @Test
    fun `a song kept in a level of its own mod also finds the common ones`() {
        `when`(quality.otherPlayableQualities(PlaybackAudioSource.MOD, "standard", false)).thenReturn(listOf("lossless"))
        val ref = ModSongRef("com.example.demo", "1")
        val song = song(ref.numericId).copy(channelId = ModSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)
        levelOfMod = "mod:master"

        assertEquals(ref.cacheKey("mod:master"), items.computeCacheKey(song))
        assertEquals(listOf("standard", "lossless").map(ref::cacheKey), keys(song, items.computeCacheKey(song)))
    }

    @Test
    fun `a song of a music server has one key for every quality`() {
        val ref = ServerSongRef("5f0c1f0e-0f5c-4a53-9d25-0a3d3b9c7e11", "track-1")
        val song = song(ref.numericId).copy(channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)

        assertTrue(keys(song, items.computeCacheKey(song)).isEmpty())
    }

    private fun keys(song: SongItem, primary: String) = items.reusableCacheKeys(song, primary, lowerToo = false)

    private fun song(id: Long, album: String = "Album") = SongItem(
        id = id,
        name = "Song",
        artist = "Artist",
        album = album,
        albumId = 1L,
        durationMs = 1_000L,
        coverUrl = null
    )
}
