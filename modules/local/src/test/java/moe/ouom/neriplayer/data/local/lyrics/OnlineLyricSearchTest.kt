package moe.ouom.neriplayer.data.local.lyrics

import android.database.sqlite.SQLiteException
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineLyricSearchTest {
    private val asked = mutableListOf<String>()
    private val lookups = mutableListOf<Pair<Collection<Long>, Collection<String>>>()

    @Test
    fun `the song named by the platform is found in the playlists`() {
        val library = library(song("灯塔", "别人") to "海", netease("纸船", "某人", 7L) to "常听")
        val search = search(source("netease", candidate("纸船", "某人", id = 7L, "纸船漂过清晨的河")), source("qq"))

        val result = search.find(library, "漂过清晨")

        assertEquals(listOf("纸船" to "常听"), result.hits.map { it.song.name to it.playlist })
        assertEquals("纸船漂过清晨的河", result.hits.single().excerpt?.text)
        assertTrue(result.hits.single().sameSong)
        assertEquals("the second platform is not needed", listOf("netease"), asked)
    }

    @Test
    fun `the next platform is asked when the first one fails or names other songs`() {
        val library = library(song("纸船", "某人") to "常听")
        val qq = source("qq", candidate("纸船", "某人"))

        val afterFailure = search(LyricSongSource { throw IOException("offline") }, qq).find(library, "漂过清晨")
        val afterOthers = search(source("netease", candidate("灯塔", "别人", 3L, "漂过清晨")), qq).find(library, "漂过清晨")

        assertEquals(listOf("纸船"), afterFailure.hits.map { it.song.name })
        assertEquals(listOf("纸船"), afterOthers.hits.map { it.song.name })
    }

    @Test
    fun `a song that is in no playlist is only named`() {
        val result = search(source("netease", candidate("灯塔", "别人", 3L, "漂过清晨"))).find(library(), "漂过清晨")

        assertEquals(emptyList<LyricHit>(), result.hits)
        assertEquals("灯塔", result.elsewhere?.title)
        assertFalse(result.failed)
    }

    @Test
    fun `no answer from any platform is a failure, an empty answer is not`() {
        val offline = LyricSongSource { throw IOException("offline") }

        assertTrue(search(offline, offline).find(library(), "漂过清晨").failed)
        val empty = search(offline, source("qq")).find(library(), "漂过清晨")
        assertFalse(empty.failed)
        assertNull(empty.elsewhere)
    }

    @Test
    fun `a search in one playlist names a song that is only in another one`() {
        val search = OnlineLyricSearch(
            listOf(source("netease", candidate("纸船", "某人", 7L, "漂过清晨"))),
            { ids, titles ->
                lookups += ids to titles
                listOf(LyricLibrarySong(song("纸船", "某人"), LyricPlace("云端歌单")))
            }
        )
        val playlist = LyricLibrary(sequenceOf(LyricLibrarySong(song("灯塔", "某人"))), onlyThese = true)

        val result = search.find(playlist, "漂过清晨")

        assertEquals(emptyList<LyricHit>(), result.hits)
        assertEquals("纸船", result.elsewhere?.title)
        assertEquals("other playlists are not asked", 0, lookups.size)
    }

    @Test
    fun `account playlists are searched by id and title`() {
        val search = OnlineLyricSearch(
            listOf(source("netease", candidate("纸船", "某人", 7L, "漂过清晨"))),
            { ids, titles ->
                lookups += ids to titles
                listOf(LyricLibrarySong(song("纸船", "某人"), LyricPlace("云端歌单")))
            }
        )

        val result = search.find(library(), "漂过清晨")

        assertEquals("云端歌单", result.hits.single().playlist)
        assertEquals(setOf(7L) to setOf("纸船"), lookups.single().let { it.first.toSet() to it.second.toSet() })
    }

    @Test
    fun `a song that was played and is in cached playlists can be opened there`() {
        val played = LyricLibrarySong(netease("纸船", "某人", 7L), LyricPlace("最近播放"))
        val cached = listOf(LyricPlace("云端歌单", LyricPlace.NETEASE, 11L), LyricPlace("通勤路上", LyricPlace.NETEASE, 12L))
        val search = OnlineLyricSearch(
            listOf(source("netease", candidate("纸船", "某人", 7L, "漂过清晨"))),
            { _, _ -> cached.map { LyricLibrarySong(netease("纸船", "某人", 7L), it) } }
        )

        val hit = search.find(LyricLibrary(sequenceOf(played)), "漂过清晨").hits.single()

        assertEquals(listOf(LyricPlace("最近播放")) + cached, hit.places)
        assertEquals("漂过清晨", hit.excerpt?.text)
    }

    @Test
    fun `in one playlist every version of the song is found`() {
        val versions = listOf(netease("纸船", "某人", 7L), netease("纸船", "某人", 8L)).mapIndexed { index, song -> song.copy(id = index + 1L) }
        fun find(onlyThese: Boolean) = search(source("netease", candidate("纸船", "某人", 7L, "漂过清晨")))
            .find(LyricLibrary(versions.asSequence().map { LyricLibrarySong(it) }, onlyThese = onlyThese), "漂过清晨").hits.map { it.song.id }

        assertEquals(listOf(1L, 2L), find(onlyThese = true))
        assertEquals("in the library they look the same", listOf(1L), find(onlyThese = false))
    }

    @Test
    fun `songs that only share the title are shown when nothing better is there`() {
        val source = source("netease", candidate("纸船", "某人", 7L, "漂过清晨"))
        val cover = song("纸船", "翻唱的人") to "翻唱"

        val alone = search(source).find(library(cover), "漂过清晨")
        val together = search(source).find(library(cover, song("纸船", "某人") to "常听"), "漂过清晨")

        assertEquals(listOf(false), alone.hits.map { it.sameSong })
        assertEquals(listOf("常听"), together.hits.map { it.playlist })
    }

    @Test
    fun `the song with the proven id comes first, its other versions follow without a line`() {
        val answer = source("netease", candidate("纸船", "某人", 7L, "漂过清晨"), candidate("风筝", "某人", 8L))
        val library = library(
            song("纸船 (Live)", "某人") to "现场", song("风筝", "某人") to "常听", song("纸船", "翻唱的人") to "翻唱", netease("纸船", "某人", 7L) to "常听"
        )

        val result = search(answer, source("qq")).find(library, "漂过清晨")

        assertEquals("songs that were not proven are left out", listOf("纸船" to "漂过清晨", "纸船 (Live)" to null), result.hits.map { it.song.name to it.excerpt?.text })
        assertEquals(listOf("netease"), asked)
    }

    @Test
    fun `another version in the playlists ends the search`() {
        val answer = source("netease", candidate("纸船", "某人", 7L, "漂过清晨"), candidate("风筝", "某人", 8L))
        val library = library(song("风筝", "某人") to "常听", song("纸船 (Live)", "某人") to "现场")

        val result = search(answer, source("qq")).find(library, "漂过清晨")

        assertEquals(listOf("纸船 (Live)" to null), result.hits.map { it.song.name to it.excerpt })
        assertNull("the song is in a playlist, only the version may differ", result.elsewhere)
        assertEquals(listOf("netease"), asked)
    }

    @Test
    fun `of two songs that look the same the confirmed one is kept`() {
        val source = source("netease", candidate("纸船", "某人", 7L, "漂过清晨"))
        val search = OnlineLyricSearch(listOf(source), { _, _ -> listOf(LyricLibrarySong(netease("纸船", "某人", 7L), LyricPlace("云端歌单"))) })

        val result = search.find(library(song("纸船 (伴奏)", "某人").copy(customName = "纸船") to "常听"), "漂过清晨")

        assertEquals(listOf("云端歌单" to "漂过清晨"), result.hits.map { it.playlist to it.excerpt?.text })
    }

    @Test
    fun `an uncertain match does not keep the next platform from being asked`() {
        val library = library(song("纸船", "翻唱的人") to "翻唱", song("风筝", "某人") to "常听")
        val sameTitle = source("netease", candidate("纸船", "某人", 7L, "漂过清晨"))
        val similar = source("netease", candidate("风筝", "某人", 8L, "别的一句"))

        val better = search(sameTitle, source("qq", candidate("纸船", "翻唱的人"))).find(library, "漂过清晨")
        val unchecked = search(similar, source("qq")).find(library, "漂过清晨")

        assertEquals("the line belongs to the other singer's song", listOf(true to null), better.hits.map { it.sameSong to it.excerpt })
        assertEquals("shown, but without a line that proves it", listOf("风筝" to null), unchecked.hits.map { it.song.name to it.excerpt })
        assertEquals(listOf("netease", "qq", "netease", "qq"), asked)
    }

    @Test
    fun `cached playlists that cannot be read leave the other playlists`() {
        val source = source("netease", candidate("纸船", "某人", 7L, "漂过清晨"))
        val search = OnlineLyricSearch(listOf(source), { _, _ -> throw SQLiteException() })

        assertEquals(listOf("常听"), search.find(library(song("纸船", "某人") to "常听"), "漂过清晨").hits.map { it.playlist })
    }

    @Test
    fun `a platform that does not answer in time is skipped`() = runTest {
        val silent = LyricSongSource { awaitCancellation() }
        val library = library(song("纸船", "某人") to "常听")
        fun searching(vararg sources: LyricSongSource) =
            OnlineLyricSearch(sources.toList(), { _, _ -> emptyList() }, StandardTestDispatcher(testScheduler))

        val found = searching(silent, source("qq", candidate("纸船", "某人"))).search(library, "漂过清晨", "漂过清晨")
        val nothing = searching(silent).search(library, "漂过清晨", "漂过清晨")

        assertEquals(listOf("纸船"), found.hits.map { it.song.name })
        assertTrue(nothing.failed)
    }

    @Test
    fun `the same words are not sent twice`() {
        val search = search(source("netease"))

        repeat(3) { search.find(library(), "漂过清晨") }
        repeat(9) { search.find(library(), "第 $it 句歌词") }
        search.find(library(), "漂过清晨")

        assertEquals("three repeats ask once, and old answers are forgotten", 11, asked.size)
    }

    private fun search(vararg sources: LyricSongSource) = OnlineLyricSearch(sources.toList(), { _, _ -> emptyList() })

    private fun OnlineLyricSearch.find(library: LyricLibrary, words: String): OnlineLyricResult =
        runBlocking { search(library, words, lyricSearchKey(words)) }

    private fun source(name: String, vararg songs: LyricSongCandidate) = LyricSongSource {
        asked += name
        songs.toList()
    }

    private fun candidate(title: String, artist: String, id: Long? = null, vararg lines: String) =
        LyricSongCandidate(title, artist, id, lines.toList())

    private fun library(vararg songs: Pair<SongItem, String?>) =
        LyricLibrary(songs.asSequence().map { (song, playlist) -> LyricLibrarySong(song, playlist?.let { LyricPlace(it) }) })

    private fun netease(name: String, artist: String, id: Long) = song(name, artist).copy(channelId = "netease", audioId = id.toString())

    private fun song(name: String, artist: String) = SongItem(
        id = (name + artist).hashCode().toLong(), name = name, artist = artist, album = "", albumId = 0L, durationMs = 0L, coverUrl = null
    )
}
