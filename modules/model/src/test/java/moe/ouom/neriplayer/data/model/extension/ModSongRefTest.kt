package moe.ouom.neriplayer.data.model.extension

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModSongRefTest {
    private val ref = ModSongRef("com.example.demo", """{"hash":"a/b:c","名":1}""")

    private fun song(channelId: String? = null, audioId: String? = null, mediaUri: String? = null) = SongItem(
        id = 1, name = "n", artist = "a", album = "b", albumId = 0, durationMs = 0, coverUrl = null,
        mediaUri = mediaUri, channelId = channelId, audioId = audioId
    )

    @Test
    fun survivesEitherStoredField() {
        assertEquals(ref, ModSongRef.from(song(ModSongRef.CHANNEL, ref.audioId)))
        assertEquals(ref, ModSongRef.from(song(mediaUri = ref.mediaUri)))
        assertTrue(song(mediaUri = ref.mediaUri).isExternalCatalogSong())
        assertFalse(song(channelId = "netease", audioId = "1").isExternalCatalogSong())
    }

    @Test
    fun malformedValuesAreNotGuessed() {
        for (raw in listOf(null, "", "v1:", "v1:nodot:YQ", "v1:com.example:", "v1:com.example:%%%", "v1:com.example:YQ==", "v2:com.example:YQ")) {
            assertNull(raw, ModSongRef.fromAudioId(raw))
        }
        for (raw in listOf("neri-mod://com.example/YQ", "neri-mod:///song/YQ", "neri-server://com.example/song/YQ")) {
            assertNull(raw, ModSongRef.fromMediaUri(raw))
        }
    }

    @Test
    fun differentSongsNeverShareIdentity() {
        val other = ref.copy(modId = "com.example.other")
        assertNotEquals(ref.numericId, other.numericId)
        assertNotEquals(ref.cacheKey("high"), other.cacheKey("high"))
        assertNotEquals(ref.cacheKey("high"), ref.cacheKey("lossless"))
        assertTrue(ref.numericId < 0)
    }

    @Test
    fun streamDescribesItsOrigin() {
        val info = ModStream("https://a", quality = "high", sourceName = "Demo", cacheKey = "k", origin = "com.example.demo").audioInfo()
        assertEquals(PlaybackAudioSource.MOD, info.source)
        assertTrue(info.source.hasFixedQuality)
        assertEquals("high", info.qualityKey)
    }
}
