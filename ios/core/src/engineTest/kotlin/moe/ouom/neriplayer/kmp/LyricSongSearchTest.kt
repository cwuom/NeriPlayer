package moe.ouom.neriplayer.kmp

import androidx.sqlite.execSQL
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.engine.lyrics.LyricFinder
import moe.ouom.neriplayer.kmp.app.LyricFinding
import moe.ouom.neriplayer.kmp.app.LyricFindings
import moe.ouom.neriplayer.kmp.app.LyricSearchEngine
import moe.ouom.neriplayer.kmp.app.LyricShelf
import moe.ouom.neriplayer.kmp.app.LyricSongSearch
import moe.ouom.neriplayer.kmp.app.LyricSpotKind
import moe.ouom.neriplayer.kmp.app.LyricStage
import moe.ouom.neriplayer.kmp.app.SongLyrics
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.DownloadRecord
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.library.adoptEdits
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.lyrics.LyricIndexFile
import moe.ouom.neriplayer.kmp.lyrics.LyricPreferences
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.lyrics.NeteaseLyricSearch
import moe.ouom.neriplayer.kmp.lyrics.PlayedLyrics
import moe.ouom.neriplayer.kmp.lyrics.songKeyOfCachedLyrics
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongSource
import okhttp3.OkHttpClient

/** 输入一句歌词，能找出是哪首歌、在哪张歌单、对上的是哪一句 */
class LyricSongSearchTest {
    private var words = ""
    private var translated = ""
    private val site = FakeHttp { """{"code":200,"lrc":{"lyric":"$words"},"tlyric":{"lyric":"$translated"}}""" }
    private val device = Device("手机") { 1_790_000_000_000L }
    private val netease = NeteaseApi(NeteaseTransport(site))
    private val edits = SongEditStore(device.context)
    private val offline = OkHttpClient.Builder().addInterceptor { throw IOException("no network") }.build()
    private val repository = LyricsRepository(device.context.database, netease, BiliApi(site), edits, LyricFinder(NeteaseLyricSearch(netease), offline))
    private val indexPath = temporaryDatabasePath() + "-lyrics"
    private val index = LyricIndexFile(indexPath)
    private val played = PlayedLyrics(device.context.database) { repository.cacheChanges.value }
    private val asked = mutableListOf<String>()
    private var answer: () -> List<LyricSongCandidate> = { emptyList() }
    private val engine = LyricSearchEngine(played, index, listOf(LyricSongSource { asked += it; answer() }))
    private val boat = Song(Platform.NETEASE, "1", "纸船", "某人", durationMs = 200_000)
    private val tower = Song(Platform.NETEASE, "2", "灯塔", "别人", durationMs = 200_000)
    private val kite = Song(Platform.NETEASE, "3", "风筝", "某人", durationMs = 200_000)

    /** 播放时取一次歌词，存进缓存 */
    private suspend fun play(song: Song, lyric: String, translation: String = "") {
        words = lyric
        translated = translation
        repository.load(song, null)
    }

    private class Page(val search: LyricSongSearch) {
        var latest = LyricFindings()
        val stages = mutableListOf<LyricStage>()

        suspend fun find(text: String, isOnline: Boolean = false, asksItself: Boolean = true, hasOtherMatches: Boolean = false): LyricFindings {
            stages.clear()
            search.search(text, isOnline, asksItself, hasOtherMatches)
            waitFor(LyricStage.READING)
            return waitFor(LyricStage.DONE, LyricStage.OFFERING, LyricStage.FAILED)
        }

        suspend fun waitFor(vararg wanted: LyricStage): LyricFindings = withTimeout(20_000) {
            while (latest.stage !in wanted || latest.stage !in stages) delay(5)
            latest
        }
    }

    private fun onPage(shelf: LyricShelf = everything(), block: suspend Page.() -> Unit) = runBlocking {
        val life = Job(coroutineContext[Job])
        val page = Page(LyricSongSearch(CoroutineScope(coroutineContext + life), engine, shelf))
        page.search.observe { page.latest = it; page.stages += it.stage }
        page.block()
        life.cancelAndJoin()
    }

    private fun everything() = LyricShelf.Everything(device.context, device.library, device.collections, edits)
    private val LyricFinding.marked: String get() = line.substring(matchStart, matchStart + matchLength)
    private val LyricFindings.titles: List<String> get() = songs.map { it.song.title }

    @Test
    fun aLineFindsTheSongAndItsPlaylist() = onPage {
        device.library.ensureFavorites()
        device.library.savePlaylist("常听", listOf(boat, tower))
        device.library.savePlaylist("睡前", listOf(boat))
        play(boat, "[00:01.00]纸船，漂过清晨的河\\n[00:05.00]下一句", "[00:01.00]Paper boats on the river")
        play(tower, "[00:01.00]灯塔照着夜里的海")

        val found = find("船 漂过").songs.single()
        assertEquals("纸船" to "纸船，漂过清晨的河", found.song.title to found.line)
        assertEquals("船，漂过", found.marked)
        assertTrue(found.isSameSong)
        assertEquals(listOf("睡前", "常听").sorted(), found.spots.filter { it.kind == LyricSpotKind.PLAYLIST }.map { it.name }.sorted())
        assertEquals(listOf("纸船"), find("PAPER BOATS on").titles, "译文也搜得到")
        assertEquals("下一句", find("河下一句").let { it.songs.single().line.takeLast(3) }, "一句话跨了两行")
        assertTrue(find("没有这一句").isEmpty)
    }

    /** 改过的歌词以改过的为准，清空的就是不想看到，换了来源的用最后存的 */
    @Test
    fun editedLyricsReplaceTheCachedOnes() = onPage {
        device.library.savePlaylist("常听", listOf(boat, tower, kite))
        play(boat, "[00:01.00]纸船漂过清晨的河")
        play(tower, "[00:01.00]清晨的灯塔")
        play(kite, "[00:01.00]清晨的风筝")
        edits.save(boat, SongEdit(lyric = "[00:01.00]自己填的一句话"))
        edits.save(tower, SongEdit(lyric = ""))
        edits.save(kite, SongEdit(title = "改过的名字", translation = "[00:01.00]A kite at dawn"))

        assertEquals(listOf("改过的名字"), find("清晨的").titles)
        assertEquals(listOf("纸船"), find("自己填的").titles)
        assertEquals(listOf("改过的名字"), find("kite at dawn").titles)
    }

    @Test
    fun lyricsSavedLaterAreFoundWithoutReadingEverythingAgain() = onPage {
        device.library.savePlaylist("常听", listOf(boat, tower))
        play(boat, "[00:01.00]纸船漂过清晨的河")
        assertEquals(listOf("纸船"), find("清晨的河").titles)
        play(tower, "[00:01.00]清晨的河边有灯塔")
        assertEquals(setOf("纸船", "灯塔"), find("清晨的河边").titles.toSet() + find("清晨的河").titles)

        val songs = SongLyrics(repository, edits, index = index)
        assertTrue(songs.cachedBytes() > repository.cachedBytes(), "索引也算进占用")
        songs.clearCache()
        assertEquals(0L, songs.cachedBytes())
        assertTrue(find("清晨的").isEmpty)
    }

    /** 一张列表里列着几首就是几首，别处的歌不掺进来 */
    @Test
    fun aListOnlyFindsItsOwnSongs() {
        val listed = LyricShelf.Listed(device.context, edits)
        onPage(listed) {
            device.library.savePlaylist("常听", listOf(boat, tower))
            val copy = boat.copy(id = "9")
            play(boat, "[00:01.00]纸船漂过清晨的河")
            play(copy, "[00:01.00]纸船漂过清晨的河")
            play(tower, "[00:01.00]清晨的河边有灯塔")
            search.setSongs(listOf(copy, kite, boat), isComplete = true)
            val found = find("清晨的河")
            assertEquals(setOf("netease:9", "netease:1"), found.songs.map { it.song.key }.toSet())
            assertTrue(found.songs.all { it.spots.isEmpty() })

            search.setSongs(listOf(boat), isComplete = true)
            assertEquals(listOf("netease:1"), find("清晨的河").songs.map { it.song.key }, "列表变了，同一句话再搜一遍")

            // 后面还有没载入的歌，没找到也不自己去问
            search.setSongs(listOf(boat), isComplete = false)
            assertEquals(LyricStage.OFFERING, find("没有载入的那首歌", isOnline = true).stage)
            assertEquals(emptyList(), asked)
        }
    }

    /** 搜着的时候改了歌词或者恢复原样，同一句话要重新找；只改歌名、又下载了一首，不用再搜 */
    @Test
    fun lyricsEditedDuringASearchAreFoundAtOnce() {
        val listed = LyricShelf.Listed(device.context, edits)
        val check: suspend Page.() -> Unit = {
            device.library.savePlaylist("常听", listOf(boat, tower))
            search.setSongs(listOf(boat, tower), isComplete = true)
            play(boat, "[00:01.00]纸船漂过清晨的河")
            assertEquals(listOf("纸船"), find("清晨的").titles)

            edits.save(boat, SongEdit(lyric = "[00:01.00]自己填的一句话"))
            assertTrue(find("清晨的").isEmpty, "歌词已经改掉了")
            assertEquals(listOf("纸船"), find("自己填的").titles)
            edits.save(tower, SongEdit(lyric = "[00:01.00]也是自己填的"))
            assertEquals(setOf("纸船", "灯塔"), find("自己填的").titles.toSet())

            stages.clear()
            edits.save(tower, SongEdit(title = "新名字", lyric = "[00:01.00]也是自己填的"))
            device.library.saveDownload(DownloadRecord(kite, "风筝.mp3", 10, "audio/mpeg", null))
            search.search("自己填的", isOnline = false, asksItself = true, hasOtherMatches = false)
            delay(600)
            assertEquals(emptyList(), stages, "歌词没变，结果不用跟着闪")

            edits.save(boat, SongEdit())
            edits.save(tower, SongEdit())
            assertEquals(listOf("纸船"), find("清晨的").titles)
        }
        onPage(listed, check)
        onPage(everything(), check)
    }

    /** 两台设备的歌词版本号碰巧一样时，同步来的那份也会换上，同一句话要重新找 */
    @Test
    fun syncedLyricsOfTheSameRevisionAreFoundAtOnce() {
        suspend fun receive(text: String) {
            val sync = checkNotNull(SongMapping.toSync(boat)).copy(matchedLyric = text, lyricSyncEdited = true, lyricSyncRevision = 1)
            device.context.edit { adoptEdits(listOf(sync to boat), onlyMissing = false) }
        }
        for (shelf in listOf(LyricShelf.Listed(device.context, edits), everything())) onPage(shelf) {
            device.library.savePlaylist("常听", listOf(boat))
            // 坏掉的一条记录不能让别的歌也搜不了
            device.context.edit { execute("INSERT OR REPLACE INTO song_edits(song_key, payload) VALUES ('netease:404', '{')") }
            search.setSongs(listOf(boat), isComplete = true)
            receive("[00:01.00]平板上填的一句话")
            assertEquals(listOf("纸船"), find("平板上填").titles)
            receive("[00:01.00]手机上填的一句话")
            assertTrue(find("平板上填").isEmpty, "歌词已经换掉了")
            assertEquals(listOf("纸船"), find("手机上填").titles)
        }
    }

    /** 后面一首新歌都没有了，列着的歌没变，也要知道已经到底：没找到时该自己去问了 */
    @Test
    fun reachingTheEndOfAListAsksOnline() = onPage(LyricShelf.Listed(device.context, edits)) {
        play(boat, "[00:01.00]纸船漂过清晨的河")
        search.setSongs(listOf(boat), isComplete = false)
        assertEquals(LyricStage.OFFERING, find("没有载入的那首歌", isOnline = true).stage)
        search.setSongs(listOf(boat), isComplete = true)
        assertEquals(LyricStage.DONE, find("没有载入的那首歌", isOnline = true).stage)
        assertEquals(listOf("没有载入的那首歌"), asked)
    }

    @Test
    fun downloadsAndHistoryAreSearchedToo() = onPage {
        device.library.saveDownload(DownloadRecord(boat, "纸船.mp3", 10, "audio/mpeg", null))
        device.library.recordPlay(tower)
        play(boat, "[00:01.00]清晨的河")
        play(tower, "[00:01.00]清晨的河边有灯塔")

        val spots = find("清晨的河").songs.associate { it.song.title to it.spots.map { spot -> spot.kind } }
        assertEquals(mapOf("纸船" to listOf(LyricSpotKind.DOWNLOADS), "灯塔" to listOf(LyricSpotKind.HISTORY)), spots)
    }

    /** 本机有结果时等用户点了才联网，什么都没有时自己去问；没核对过的不给出那句歌词 */
    @Test
    fun theOnlineAnswerIsAskedForOnlyWhenNeeded() = onPage {
        device.library.savePlaylist("常听", listOf(boat, kite))
        play(boat, "[00:01.00]纸船漂过清晨的河")
        answer = { listOf(LyricSongCandidate("风筝", "某人", 3L, listOf("风筝越过清晨的河"))) }

        val local = find("清晨的河流", isOnline = true)
        assertEquals(LyricStage.DONE to listOf("风筝"), local.stage to local.titles)
        assertTrue(local.songs.single().run { isSameSong && line.isEmpty() }, "平台给的那句和搜的不完全一样")
        assertEquals(listOf("清晨的河流"), asked)

        val offered = find("过清晨的河", isOnline = true)
        assertEquals(LyricStage.OFFERING to listOf("纸船"), offered.stage to offered.titles)
        assertEquals(1, asked.size)
        stages.clear()
        search.askOnline()
        val all = waitFor(LyricStage.DONE)
        assertEquals(listOf("纸船" to "过清晨的河", "风筝" to "过清晨的河"), all.songs.map { it.song.title to it.marked })
    }

    @Test
    fun aSongThatIsNowhereIsNamed() = onPage {
        device.library.savePlaylist("常听", listOf(boat))
        answer = { listOf(LyricSongCandidate("远方的列车", "别人", 7L, listOf("开往远方的列车"))) }
        val found = find("开往远方的列车", isOnline = true)
        assertEquals("远方的列车" to "别人", found.elsewhereTitle to found.elsewhereArtist)
        assertFalse(found.isEmpty)

        answer = { throw IOException("offline") }
        assertEquals(LyricStage.FAILED, find("另外一句没听过的", isOnline = true).stage)
        answer = { emptyList() }
        stages.clear()
        search.askOnline()
        waitFor(LyricStage.DONE).let { assertTrue(it.foundNoMore && it.elsewhereTitle == null) }
    }

    @Test
    fun theSameWordsAreNotSearchedTwiceAndClearingForgetsThem() = onPage {
        device.library.savePlaylist("常听", listOf(boat))
        play(boat, "[00:01.00]纸船漂过清晨的河")
        find("清晨的河")
        stages.clear()
        search.search(" 清晨的河 ", isOnline = false, asksItself = true, hasOtherMatches = false)
        delay(600)
        assertEquals(emptyList(), stages, "页面回来时不重搜")

        search.pause()
        device.library.savePlaylist("新的", listOf(boat))
        assertEquals(2, find("清晨的河").songs.single().spots.size, "歌单变了要再搜一遍")
        search.clear()
        stages.clear()
        search.search("短", isOnline = false, asksItself = true, hasOtherMatches = false)
        delay(400)
        assertEquals(LyricFindings("短"), latest, "太短不搜，但要知道轮到它了")
        search.clear()
        delay(50)
        assertEquals(LyricFindings(), latest)
    }

    /** 缓存里的名字是歌曲标识加各项偏好，哔哩哔哩的多两项；歌曲标识自己也可能带竖线 */
    @Test
    fun theSongIsRecognisedInEveryCacheRow() = onPage {
        fun rest(key: String) = songKeyOfCachedLyrics(key)
        assertEquals("netease:1", rest("netease:1|null|true|false|true"))
        assertEquals("bili:BV1:7", rest("bili:BV1:7|KUGOU|true|false|true||true"))
        assertEquals("bili:BV1", rest("bili:BV1|null|false|true|true|zh-Hans|false"))
        assertEquals("mod:v1:a:x|y", rest("mod:v1:a:x|y|QQ|true|false|false"))

        device.library.savePlaylist("常听", listOf(boat))
        play(boat, "[00:01.00]第一家的清晨")
        repository.preferences = LyricPreferences(source = LyricSource.NETEASE)
        delay(5)
        play(boat, "[00:01.00]第二家的清晨")
        val rows = device.context.database.use { query("SELECT song_key FROM lyrics_cache") { rest(it.getText(0)) } }
        assertEquals(listOf("netease:1", "netease:1"), rows)
        assertEquals("第二家的清晨", find("家的清晨").songs.single().line)
        assertTrue(find("第一家的清晨").isEmpty)
    }

    @Test
    fun theAnonymousClientAsksForLyricsWithoutCookies() = runBlocking {
        val reply = netease.searchReply("清晨的河", type = 1006, limit = 30)
        assertTrue("\"code\":200" in reply)
        assertTrue(site.requests.none { request -> request.headers.any { (name, value) -> name.equals("Cookie", ignoreCase = true) && "MUSIC_U" in value } })
    }

    /** 坏掉的索引重新建，不影响结果；坏掉的那份歌词当作没有 */
    @Test
    fun brokenFilesDoNotStopTheSearch() = onPage {
        device.library.savePlaylist("常听", listOf(boat, tower))
        play(boat, "[00:01.00]纸船漂过清晨的河")
        play(tower, "[00:01.00]清晨的灯塔")
        device.context.database.transaction { execute("UPDATE lyrics_cache SET payload = 'not json' WHERE song_key LIKE 'netease:2|%'") }
        assertEquals(listOf("纸船"), find("清晨的").titles)
        damageIndex()
        assertEquals(listOf("纸船"), find("漂过清晨").titles)
        // 别的版本建的索引也一样
        changeIndex("PRAGMA user_version = 99")
        assertEquals(listOf("纸船"), find("过清晨的").titles)
        // 建到一半被打断，表在，版本还没写上
        changeIndex("PRAGMA user_version = 0")
        assertEquals(listOf("纸船"), find("清晨的河").titles)
    }

    /** 几千首都存过歌词：第一次整理在后台，之后每次输入都要很快 */
    @Test
    fun thousandsOfSongsStayQuick() = onPage {
        val songs = (1..2_000).map { Song(Platform.NETEASE, it.toString(), "第${it}首", "某人", durationMs = 200_000) }
        device.library.savePlaylist("很多", songs)
        val lines = (1..50).joinToString(",") { """{"text":"这是随便写的第${it}行歌词没有什么意思","startMs":$it,"endMs":${it + 1},"translation":"A made up line number $it"}""" }
        device.context.database.transaction {
            executeEach("INSERT INTO lyrics_cache(song_key, payload, saved_at) VALUES (?, ?, ?)", songs) { song ->
                arrayOf("${song.key}|null|true|false|true", """{"lines":[{"text":"第${song.id}首独有的那一句","startMs":0,"endMs":1},$lines],"isSynced":true,"gap":"NONE"}""", song.id.toLong())
            }
        }
        val first = measureTime { assertEquals(listOf("第77首"), find("第77首独有的那一句").titles) }
        val next = measureTime { assertEquals(listOf("第1999首"), find("第1999首独有的那一句").titles) }
        println("COST lyric search over 2000 songs: first $first, then $next including the 250 ms typing pause")
        assertTrue(next.inWholeMilliseconds < 2_000, "之后每次搜索用了 $next")
        assertNull(latest.elsewhereTitle)
    }

    private fun changeIndex(sql: String) {
        val connection = createSqliteDriver().open(File(indexPath, "index.db").path)
        try { connection.execSQL(sql) } finally { connection.close() }
    }

    private fun damageIndex() {
        File(indexPath).listFiles().orEmpty().forEach { it.writeBytes("this is not a database, only some text that is long enough to be read as a header".encodeToByteArray()) }
    }
}
