package moe.ouom.neriplayer.data.model.lyrics

import com.google.gson.JsonParser
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LyricSyncPersistenceTest {

    @Test
    fun `persistence json round trips every field`() {
        val persistence = LyricSyncPersistence(
            revision = 3L,
            edited = true,
            romanized = "roma",
            originalRomanized = "original roma",
            source = MusicPlatform.CLOUD_MUSIC,
            matchedSongId = "42",
            userOffsetMs = -250L,
            modInfo = ModSongInfo(listOf(ModArtistLink("7", "Artist")), "album", listOf(ModBadge("SQ", "tertiary")), "sign in")
        )

        assertEquals(persistence, readLyricSyncPersistence(persistence.toPersistenceJson()))
    }

    @Test
    fun `only known YouTube labels are restored alongside existing lyrics`() {
        val expected = LyricSyncPersistence(revision = 2L, romanized = "roma")
        val tagged = readLyricSyncPersistence(
            """{"revision":2,"romanized":"roma","youtubeContentLabel":"MUSIC_VIDEO"}"""
        )
        val saved = JsonParser.parseString(tagged.toPersistenceJson()).asJsonObject
        assertEquals("MUSIC_VIDEO", saved.get("youtubeContentLabel")?.asString)
        assertEquals("roma", tagged.romanized)
        assertEquals(expected, readLyricSyncPersistence("""{"revision":2,"romanized":"roma"}"""))
        assertEquals(expected, readLyricSyncPersistence("""{"revision":2,"romanized":"roma","youtubeContentLabel":"FUTURE"}"""))
    }

    @Test
    fun `an unknown lyric source from a newer build decodes as no source`() {
        val restored = readLyricSyncPersistence(
            """{"revision":2,"source":"FUTURE_PLATFORM","matchedSongId":"7","userOffsetMs":120}"""
        )

        assertEquals(
            LyricSyncPersistence(revision = 2L, source = null, matchedSongId = "7", userOffsetMs = 120L),
            restored
        )
    }

    @Test
    fun `what a mod said about a song is optional in every part`() {
        assertEquals(null, readLyricSyncPersistence("""{"revision":2}""").modInfo)
        assertEquals(ModSongInfo(albumId = "9"), readLyricSyncPersistence("""{"modInfo":{"albumId":"9"}}""").modInfo)
        assertEquals(null, ModSongInfo().orNull())
    }

    @Test
    fun `missing persistence json yields defaults while a null payload is rejected`() {
        assertEquals(LyricSyncPersistence(), readLyricSyncPersistence(null))
        assertThrows(IllegalArgumentException::class.java) { readLyricSyncPersistence("null") }
    }
}
