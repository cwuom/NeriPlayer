package moe.ouom.neriplayer.data.local.lyrics

import android.database.sqlite.SQLiteException
import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongSource
import moe.ouom.neriplayer.platform.search.names.OtherNameCandidate
import moe.ouom.neriplayer.platform.search.names.OtherNameSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineNameSearchTest {
    private val asked = mutableListOf<String>()
    private val boat = OtherNameCandidate("Paper Boat", "某人", listOf("纸船"), neteaseId = 7L)
    private val library = library(song("灯塔", "别人"), song("Paper Boat", "某人"))

    @Test
    fun `the first platform that knows the title ends the search`() {
        val result = names(source("netease", boat), source("qq", boat)).find(library, "纸船")

        assertEquals(listOf("Paper Boat" to "纸船"), result.hits.map { it.song.name to it.otherName })
        assertEquals(listOf("常听"), result.hits.map { it.playlist })
        assertEquals(listOf("netease"), asked)
    }

    @Test
    fun `the next platform is asked when the song is in no playlist or nobody answers`() {
        val other = OtherNameCandidate("Little Boat", "别人", listOf("纸船"))
        val offline = OtherNameSource { throw IOException("offline") }

        val result = names(offline, source("netease", other), source("qq"), source("bilibili", boat)).find(library, "纸船")

        assertEquals(listOf("Paper Boat"), result.hits.map { it.song.name })
        assertEquals(listOf("netease", "qq", "bilibili"), asked)
        assertTrue(names(offline, offline).find(library, "纸船").failed)
        assertFalse(names(offline, source("qq")).find(library, "纸船").failed)
    }

    @Test
    fun `the same singer comes first and cached playlists are searched by id and title`() {
        val lookups = mutableListOf<Pair<Set<Long>, Set<String>>>()
        val search = OnlineNameSearch(listOf(source("netease", boat)), { ids, titles ->
            lookups += ids.toSet() to titles.toSet()
            listOf(LyricLibrarySong(song("Paper Boat", "某人"), LyricPlace("云端歌单")))
        })

        val hits = search.find(library(song("Paper Boat", "翻唱的人")), "纸船").hits

        assertEquals(listOf("云端歌单" to true, "常听" to false), hits.map { it.playlist to it.sameSong })
        assertEquals(listOf(setOf(7L) to setOf("Paper Boat")), lookups)
    }

    @Test
    fun `a cover that borrows the lyrics of the original is not the original`() {
        val cover = song("Paper Boat", "翻唱的人").copy(matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = "7")

        val hits = names(source("netease", boat)).find(library(cover, cover.copy(id = 2L, name = "别的名字")), "纸船").hits

        assertEquals(listOf("Paper Boat" to false), hits.map { it.song.name to it.sameSong })
    }

    @Test
    fun `a video title leads to a song that is only in a cached playlist`() {
        val video = OtherNameCandidate("【纸船】【某人-Paper Boat】", "上传的人", isVideo = true)
        val search = OnlineNameSearch(listOf(source("bilibili", video)), { _, titles ->
            listOf(song("Paper Boat", "某人"), song("灯塔", "别人")).filter { it.name in titles }.map { LyricLibrarySong(it, LyricPlace("云端歌单")) }
        })

        assertEquals(listOf("Paper Boat" to "云端歌单"), search.find(library(song("灯塔", "别人")), "纸船").hits.map { it.song.name to it.playlist })
    }

    @Test
    fun `one playlist keeps every version and does not look at cached playlists`() {
        val versions = listOf(1L, 2L).map { song("Paper Boat", "某人").copy(id = it) }
        val playlist = LyricLibrary(versions.asSequence().map { LyricLibrarySong(it) }, onlyThese = true)
        val search = OnlineNameSearch(listOf(source("netease", boat)), { _, _ -> error("not needed") })

        assertEquals(listOf(1L, 2L), search.find(playlist, "纸船").hits.map { it.song.id })
    }

    @Test
    fun `cached playlists that cannot be read leave the other playlists`() {
        val search = OnlineNameSearch(listOf(source("netease", boat)), { _, _ -> throw SQLiteException() })

        assertEquals(listOf("Paper Boat"), search.find(library, "纸船").hits.map { it.song.name })
    }

    @Test
    fun `short words are only titles, long ones only lyrics`() {
        val search = both(names = source("name"), lyrics = lyrics("lyric"))

        search.find(library, "纸船")
        assertEquals(listOf("name"), asked)
        asked.clear()
        search.find(library, "纸船漂过清晨的河".repeat(4))
        assertEquals(listOf("lyric"), asked)
        asked.clear()
        search.find(library, "纸船漂过")
        assertEquals(setOf("name", "lyric"), asked.toSet())
    }

    @Test
    fun `a proven line is added to the titles, a guess is not`() {
        val library = library(song("Paper Boat", "某人"), netease("灯塔", "别人", 8L), song("风筝", "别人"))
        val named = source("name", boat.copy(otherNames = listOf("纸船漂过")))
        val proven = lyrics("lyric", LyricSongCandidate("灯塔", "别人", 8L, listOf("纸船漂过清晨的河")))
        val guess = lyrics("lyric", LyricSongCandidate("风筝", "别人"))

        fun found(names: OtherNameSource, lyrics: LyricSongSource) = both(names, lyrics).find(library, "纸船漂过").hits.map { it.song.name }

        assertEquals(listOf("Paper Boat", "灯塔"), found(named, proven))
        assertEquals(listOf("Paper Boat"), found(named, guess))
        assertEquals(listOf("风筝"), found(source("name"), guess))
    }

    @Test
    fun `a proven line is kept when the title only belongs to someone else`() {
        val cover = netease("Paper Boat", "翻唱的人", 8L)
        val original = source("name", boat.copy(otherNames = listOf("纸船漂过")))
        val line = lyrics("lyric", LyricSongCandidate("Paper Boat", "翻唱的人", 8L, listOf("纸船漂过清晨的河")))

        val hit = both(original, line).find(library(cover), "纸船漂过").hits.single()

        assertTrue(hit.isCertain)
        assertNull(hit.otherName)
    }

    @Test
    fun `an unanswered half can be repeated unless the other half has something to say`() {
        val offline = OtherNameSource { throw IOException("offline") }
        val silent = LyricSongSource { throw IOException("offline") }
        val elsewhere = lyrics("lyric", LyricSongCandidate("海边", "别人", 9L, listOf("纸船漂过清晨的河")))

        assertTrue(both(offline, lyrics("lyric")).find(library, "纸船漂过").failed)
        assertTrue(both(source("name"), silent).find(library, "纸船漂过").failed)
        assertFalse(both(source("name"), lyrics("lyric")).find(library, "纸船漂过").failed)
        val named = both(offline, elsewhere).find(library, "纸船漂过")
        assertFalse(named.failed)
        assertEquals("海边", named.elsewhere?.title)
    }

    private fun both(names: OtherNameSource, lyrics: LyricSongSource) =
        OnlineSongSearch(names(names), OnlineLyricSearch(listOf(lyrics), { _, _ -> emptyList() }))

    private fun names(vararg sources: OtherNameSource) = OnlineNameSearch(sources.toList(), { _, _ -> emptyList() })

    private fun OnlineNameSearch.find(library: LyricLibrary, words: String) = runBlocking { search(library, words) }

    private fun OnlineSongSearch.find(library: LyricLibrary, words: String) = runBlocking { search(library, words, lyricSearchKey(words)) }

    private fun source(name: String, vararg songs: OtherNameCandidate) = OtherNameSource { synchronized(asked) { asked += name }; songs.toList() }

    private fun lyrics(name: String, vararg songs: LyricSongCandidate) = LyricSongSource { synchronized(asked) { asked += name }; songs.toList() }

    private fun library(vararg songs: SongItem) = LyricLibrary(songs.asSequence().map { LyricLibrarySong(it, LyricPlace("常听")) })

    private fun netease(name: String, artist: String, id: Long) = song(name, artist).copy(channelId = "netease", audioId = id.toString())

    private fun song(name: String, artist: String) = SongItem(
        id = (name + artist).hashCode().toLong(), name = name, artist = artist, album = "", albumId = 0L, durationMs = 0L, coverUrl = null
    )
}
