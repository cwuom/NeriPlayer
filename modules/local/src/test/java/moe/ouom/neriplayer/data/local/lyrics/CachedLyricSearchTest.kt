package moe.ouom.neriplayer.data.local.lyrics

import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CachedLyricSearchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var directory: File
    private val askedIds = mutableListOf<List<Long>>()
    private var cachedPlaylistSongs = emptyList<LyricLibrarySong>()

    @Before
    fun createDirectory() {
        directory = File(folder.root, "lyrics_cache")
    }

    @Test
    fun `songs are found by their cached lyrics and by lyrics saved with them`() {
        writeLyrics(1L, "纸船漂过清晨的河", translation = "Paper boats on the morning river")
        val library = library(
            netease(1L, "纸船") to "常听",
            song(2L, "Paper", matchedLyric = "[00:01.00]Fold a paper boat\n[00:04.00]let it go") to "英文"
        )
        val search = search()

        assertEquals(listOf("纸船" to "常听"), search.find(library, "漂過清晨"))
        assertEquals(listOf("纸船" to "常听"), search.find(library, "PAPER BOATS"))
        assertEquals(listOf("Paper" to "英文"), search.find(library, "boat let it"))
        assertEquals(emptyList<Any>(), search.find(library, "没有这一句"))
    }

    @Test
    fun `the matching line is shown as it was written`() {
        writeLyrics(1L, "纸船，漂过清晨的河")
        val library = library(netease(1L, "纸船") to null)

        val excerpt = runBlocking { search().search(library, lyricSearchKey("船漂过")).last() }.hits.single().excerpt!!

        assertEquals("纸船，漂过清晨的河", excerpt.text)
        assertEquals("船，漂过", excerpt.text.substring(excerpt.start, excerpt.end))
    }

    @Test
    fun `only changed lyrics are read again`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        writeLyrics(2L, "灯塔照着夜里的海")
        val library = library(netease(1L, "纸船") to null, netease(2L, "灯塔") to null)
        val search = search()
        search.find(library, "清晨")
        val untouched = lyricsFile(2L)
        val time = untouched.lastModified()
        untouched.writeText("not json")
        untouched.setLastModified(time)

        writeLyrics(1L, "风筝越过屋顶", modified = time + 5_000L)

        assertEquals(listOf("纸船" to null), search.find(library, "风筝越过"))
        assertEquals(emptyList<Any>(), search.find(library, "清晨"))
        assertEquals("the unchanged row stays in the index", setOf("n:2"), indexedKeys("夜里的海"))
    }

    @Test
    fun `a search without changes answers in one step`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val library = library(netease(1L, "纸船") to null)
        val search = search()
        search.find(library, "清晨")

        val steps = runBlocking { search.search(library, lyricSearchKey("清晨")).toList() }

        assertEquals(listOf(true), steps.map { it.finished })
    }

    @Test
    fun `lyrics that are gone or unreadable give no result`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        writeLyrics(2L, "清晨的灯塔")
        lyricsFile(3L).writeText("{")
        val library = library(netease(1L, "纸船") to null, netease(2L, "灯塔") to null, netease(3L, "坏的") to null)
        val search = search()
        assertEquals(2, search.find(library, "清晨").size)

        assertTrue(lyricsFile(1L).delete())

        assertEquals(listOf("灯塔" to null), search.find(library, "清晨"))
    }

    @Test
    fun `a song outside the library is looked up in the cached account playlists`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        writeLyrics(9L, "清晨没人认识的歌")
        cachedPlaylistSongs = listOf(LyricLibrarySong(netease(1L, "纸船"), LyricPlace("云端歌单")))

        assertEquals(listOf("纸船" to "云端歌单"), search().find(library(), "清晨"))
        assertEquals(setOf(1L, 9L), askedIds.flatten().toSet())
    }

    @Test
    fun `a download and its online version are shown once, other songs with the same lyrics are kept`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val lyric = "[00:01.00]清晨的第一班车"
        val library = library(
            netease(1L, "纸船") to "常听",
            netease(1L, "纸船").copy(localFilePath = "/music/a.flac", mediaUri = "/music/a.flac") to "已下载",
            song(5L, "首班车", matchedLyric = lyric) to null,
            song(6L, "首班车 (Live)", matchedLyric = lyric) to null
        )

        val found = search().find(library, "清晨")

        assertEquals(setOf("纸船" to "常听", "首班车" to null, "首班车 (Live)" to null), found.toSet())
        assertEquals(3, found.size)
    }

    @Test
    fun `a damaged index is built again`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val library = library(netease(1L, "纸船") to null)
        val search = search()
        search.find(library, "清晨")
        indexFile().writeBytes(ByteArray(8_192) { 7 })

        assertEquals("nothing else changed, the lyrics are still read again", listOf("纸船" to null), search.find(library, "清晨"))
    }

    @Test
    fun `an index that cannot be used is reported as an incomplete search`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        assertTrue(File(indexFile(), "in the way").mkdirs())

        val result = runBlocking { search().search(library(netease(1L, "纸船") to null), lyricSearchKey("清晨")).last() }

        assertTrue(result.finished)
        assertFalse(result.complete)
        assertEquals(emptyList<LyricHit>(), result.hits)
    }

    @Test
    fun `every copy of a song brings its lyrics, the first one names the playlist`() {
        val plain = song(5L, "首班车")
        val library = library(
            plain to "常听",
            plain.copy(matchedLyric = "[00:01.00]清晨的第一班车") to "最近播放",
            song(6L, "只有译文").copy(matchedTranslatedLyric = "[00:01.00]清晨的译文") to "英文"
        )

        assertEquals(setOf("首班车" to "常听", "只有译文" to "英文"), search().find(library, "清晨的").toSet())
    }

    @Test
    fun `cleared lyrics stay hidden, a file downloaded from the platform uses the cached ones`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        writeLyrics(2L, "清晨的灯塔")
        val file = song(77L, "灯塔").copy(localFilePath = "/music/b.mp3", mediaUri = "/music/b.mp3", sourceStableKey = "2|netease|")
        val library = library(netease(1L, "纸船").copy(matchedLyric = "") to null, file to "本地")

        assertEquals(listOf("灯塔" to "本地"), search().find(library, "清晨"))
    }

    @Test
    fun `replaced lyrics do not come back through a cached playlist, a missing translation does`() {
        writeLyrics(7L, "纸船漂过清晨的河", translation = "A paper boat at dawn")
        val replaced = netease(7L, "纸船").copy(matchedLyric = "[00:01.00]换过的一句话")
        cachedPlaylistSongs = listOf(LyricLibrarySong(netease(7L, "纸船"), LyricPlace("缓存的歌单")))

        assertEquals(emptyList<Pair<String, String?>>(), search().find(library(replaced to "常听"), "漂过清晨"))
        assertEquals(listOf("纸船" to "常听"), search().find(library(replaced to "常听"), "paper boat"))
        val noTranslation = netease(7L, "纸船").copy(matchedTranslatedLyric = "")
        assertEquals(emptyList<Pair<String, String?>>(), search().find(library(noTranslation to "常听"), "paper boat"))
        assertEquals("only the song that was found is asked about, for its other playlists", listOf(listOf(7L)), askedIds)
    }

    @Test
    fun `a song that was only played also gets the cached playlists it is in`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val first = LyricPlace("云端歌单", LyricPlace.NETEASE, 11L)
        val second = LyricPlace("通勤路上", LyricPlace.NETEASE, 12L)
        cachedPlaylistSongs = listOf(first, second).map { LyricLibrarySong(netease(1L, "纸船"), it) }

        val hit = search().hits(LyricLibrary(sequenceOf(LyricLibrarySong(netease(1L, "纸船"), LyricPlace("最近播放")))), "清晨").single()

        assertEquals(listOf(LyricPlace("最近播放"), first, second), hit.places)
        assertEquals("the playlist that can be opened is named", "云端歌单", hit.playlist)
    }

    @Test
    fun `a favorite playlist is not listed again under its cached name`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val favorite = LyricPlace("改过的名字", LyricPlace.NETEASE, 11L)
        cachedPlaylistSongs = listOf(LyricLibrarySong(netease(1L, "纸船"), LyricPlace("旧名字", LyricPlace.NETEASE, 11L)))

        val hit = search().hits(LyricLibrary(sequenceOf(LyricLibrarySong(netease(1L, "纸船"), favorite))), "清晨").single()

        assertEquals(listOf(favorite), hit.places)
    }

    @Test
    fun `a file that looks like a played song also gets the cached playlists of that song`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val cloud = LyricPlace("云端歌单", LyricPlace.NETEASE, 11L)
        cachedPlaylistSongs = listOf(LyricLibrarySong(netease(1L, "纸船"), cloud))
        val file = song(77L, "纸船", matchedLyric = "[00:01.00]纸船漂过清晨的河")

        val hit = search().hits(library(file to "本地", netease(1L, "纸船") to "最近播放"), "清晨").single()

        assertEquals(77L, hit.song.id)
        assertEquals(listOf(LyricPlace("本地"), LyricPlace("最近播放"), cloud), hit.places)
    }

    @Test
    fun `a full list still learns the other playlists of the songs in it`() {
        fun copy(id: Long, number: Int) = song(id, "歌 $number", matchedLyric = "[00:01.00]清晨的第 $number 班车")
        val first = List(50) { copy(it + 1L, it) to "甲" }
        val second = listOf(copy(101L, 60) to "乙", copy(102L, 7) to "乙")

        val hits = search().hits(library(*(first + second).toTypedArray()), "清晨的第")

        assertEquals(50, hits.size)
        assertEquals(listOf(LyricPlace("甲"), LyricPlace("乙")), hits.single { it.song.name == "歌 7" }.places)
        assertEquals("songs that are not shown bring nothing", 1, hits.count { LyricPlace("乙") in it.places })
    }

    @Test
    fun `in one playlist every version of a song is found, not only the first`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        writeLyrics(2L, "清晨的河上有纸船")
        writeLyrics(3L, "没有对上的版本")
        val versions = listOf(1L, 2L, 3L).map { LyricLibrarySong(netease(it, "纸船")) }

        val hits = search().hits(LyricLibrary(versions.asSequence(), onlyThese = true), "清晨")

        assertEquals(mapOf(1L to "纸船漂过清晨的河", 2L to "清晨的河上有纸船"), hits.associate { it.song.id to it.excerpt?.text })
    }

    @Test
    fun `cached playlists that cannot be read leave the songs that were found`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val search = CachedLyricSearch(directory, { throw SQLiteException() })

        val result = runBlocking { search.search(library(netease(1L, "纸船") to "常听"), lyricSearchKey("清晨")).last() }

        assertEquals(listOf("常听"), result.hits.map { it.playlist })
        assertTrue(result.complete)
    }

    @Test
    fun `a download and its online version keep the playlists of both`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val local = LyricPlace("本机歌单", LyricPlace.LOCAL, 5L)
        val online = LyricPlace("云端歌单", LyricPlace.NETEASE, 11L)
        val download = netease(1L, "纸船").copy(localFilePath = "/music/a.flac", mediaUri = "/music/a.flac")

        val hit = search().hits(LyricLibrary(sequenceOf(LyricLibrarySong(download, local), LyricLibrarySong(netease(1L, "纸船"), online))), "清晨").single()

        assertEquals("/music/a.flac", hit.song.localFilePath)
        assertEquals(listOf(local, online), hit.places)
    }

    @Test
    fun `a file that cannot be read makes the search incomplete and is read next time`() = runBlocking {
        writeLyrics(7L, "纸船漂过清晨的河")
        val reply = lyricsFile(7L).readText()
        lyricsFile(7L).delete()
        lyricsFile(7L).mkdirs()
        val search = search()
        val songs = library(netease(7L, "纸船") to "常听")
        assertFalse(search.search(songs, lyricSearchKey("漂过清晨")).last().complete)

        lyricsFile(7L).delete()
        lyricsFile(7L).writeText(reply)
        assertEquals(listOf("纸船" to "常听"), search.find(songs, "漂过清晨"))
        assertTrue(search.search(songs, lyricSearchKey("漂过清晨")).last().complete)
    }

    @Test
    fun `a directory that cannot be listed makes the search incomplete and keeps the index`() = runBlocking {
        writeLyrics(7L, "纸船漂过清晨的河")
        val songs = library(netease(7L, "纸船") to "常听")
        search().find(songs, "漂过清晨")
        try {
            // Windows 和 root 用户不受这个权限限制，没法造出这种情况
            assumeTrue(directory.setReadable(false) && directory.listFiles() == null)
            val result = search().search(library(song(5L, "首班车", matchedLyric = "[00:01.00]第一班车") to "常听"), lyricSearchKey("第一班")).last()
            assertFalse(result.complete)
            assertEquals("lyrics saved with the song need no directory", listOf("首班车"), result.hits.map { it.song.name })
        } finally {
            directory.setReadable(true)
        }
        assertEquals(setOf("n:7"), indexedKeys("漂过清晨"))
    }

    @Test
    fun `songs that are still loading make the search incomplete`() = runBlocking {
        assertFalse(search().search(LyricLibrary(emptySequence(), complete = false), lyricSearchKey("漂过清晨")).last().complete)
    }

    @Test
    fun `clearing the lyrics cache also removes the index`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val library = library(netease(1L, "纸船") to null)
        val search = search()
        search.find(library, "清晨")
        assertTrue(indexFile().isFile)

        assertTrue(directory.deleteRecursively())

        assertFalse(indexFile().exists())
        assertEquals(emptyList<Any>(), search.find(library, "清晨"))
    }

    @Test
    fun `rows without an owner are dropped once they are the majority`() {
        repeat(420) { writeLyrics(it + 1L, "清晨的第 $it 首") }
        val search = search()
        search.find(library(), "清晨")
        assertEquals(420, indexedKeys("清晨").size)

        repeat(100) { assertTrue(lyricsFile(it + 1L).delete()) }
        search.find(library(), "清晨")
        assertEquals("a few leftovers are not worth a rewrite", 420, indexedKeys("清晨").size)

        repeat(300) { assertTrue(lyricsFile(it + 101L).delete()) }
        search.find(library(), "清晨")
        assertEquals(20, indexedKeys("清晨").size)
    }

    @Test
    fun `a common phrase shows a limited number of songs`() {
        val songs = List(80) { song(it + 1L, "歌 $it", matchedLyric = "[00:01.00]清晨的第 $it 班车") to null }

        assertEquals(50, search().find(library(*songs.toTypedArray()), "清晨的第").size)
    }

    @Test
    fun `cached playlists are asked in small parts and no longer than needed`() {
        repeat(420) { writeLyrics(it + 1L, "清晨的第 $it 首") }
        search().find(library(), "清晨")
        assertEquals(420, askedIds.flatten().toSet().size)
        assertTrue(askedIds.all { it.size <= 200 })
        askedIds.clear()

        cachedPlaylistSongs = List(420) { LyricLibrarySong(netease(it + 1L, "歌 $it"), LyricPlace("云端歌单")) }

        assertEquals(50, search().find(library(), "清晨").size)
        assertEquals(1, askedIds.size)
    }

    @Test
    fun `a search in one playlist leaves everything else alone`() {
        repeat(420) { writeLyrics(it + 1L, "清晨的第 $it 首") }
        search().find(library(), "清晨")
        repeat(400) { assertTrue(lyricsFile(it + 1L).delete()) }
        askedIds.clear()
        cachedPlaylistSongs = listOf(LyricLibrarySong(netease(402L, "别处的歌"), LyricPlace("云端歌单")))
        val playlist = LyricLibrary(sequenceOf(LyricLibrarySong(netease(401L, "纸船"))), onlyThese = true)

        assertEquals(listOf("纸船" to null), search().find(playlist, "清晨"))
        assertEquals("other playlists are not asked", emptyList<Any>(), askedIds)
        assertEquals("lyrics of other songs stay in the index", 420, indexedKeys("清晨").size)
    }

    @Test
    fun `a song remembers every playlist it is in`() {
        writeLyrics(1L, "纸船漂过清晨的河")
        val places = listOf(LyricPlace("常听", LyricPlace.LOCAL, 5L), LyricPlace("云端", LyricPlace.NETEASE, 9L), LyricPlace("最近播放"))
        val songs = (places + places.first()).map { LyricLibrarySong(netease(1L, "纸船"), it) }

        val hit = runBlocking { search().search(LyricLibrary(songs.asSequence()), lyricSearchKey("清晨")).last() }.hits.single()

        assertEquals(places, hit.places)
        assertEquals("常听", hit.playlist)
    }

    private fun search() = CachedLyricSearch(directory, { ids -> askedIds += ids; cachedPlaylistSongs })

    private fun CachedLyricSearch.find(library: LyricLibrary, words: String): List<Pair<String, String?>> =
        hits(library, words).map { it.song.name to it.playlist }

    private fun CachedLyricSearch.hits(library: LyricLibrary, words: String): List<LyricHit> =
        runBlocking { search(library, lyricSearchKey(words)).last().hits }

    private fun library(vararg songs: Pair<SongItem, String?>) =
        LyricLibrary(songs.asSequence().map { (song, playlist) -> LyricLibrarySong(song, playlist?.let { LyricPlace(it) }) })

    private fun indexFile() = File(directory, "search/index.db")

    private fun indexedKeys(words: String): Set<String> =
        LyricSearchIndex.open(File(directory, "search")).use { it.find(lyricSearchKey(words)) }

    private fun lyricsFile(id: Long) = File(directory, "netease_$id.json")

    private fun writeLyrics(id: Long, line: String, translation: String? = null, modified: Long? = null) {
        directory.mkdirs()
        val reply = JSONObject().put("code", 200).put("lrc", JSONObject().put("lyric", "[00:01.00]$line"))
        translation?.let { reply.put("tlyric", JSONObject().put("lyric", "[00:01.00]$it")) }
        lyricsFile(id).writeText(reply.toString())
        // 播放器写歌词时先写临时文件再改名，目录的修改时间也会变
        modified?.let { time -> listOf(lyricsFile(id), directory).forEach { it.setLastModified(time) } }
    }

    private fun netease(id: Long, name: String) = song(id, name).copy(channelId = "netease", audioId = id.toString())

    private fun song(id: Long, name: String, matchedLyric: String? = null) = SongItem(
        id = id, name = name, artist = "某人", album = "", albumId = 0L, durationMs = 0L, coverUrl = null, matchedLyric = matchedLyric
    )
}
