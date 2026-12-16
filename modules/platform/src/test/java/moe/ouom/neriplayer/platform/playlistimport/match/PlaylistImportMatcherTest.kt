package moe.ouom.neriplayer.platform.playlistimport.match

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistImportMatcherTest {
    private class FakeSources(
        val netease: (String) -> List<SongItem> = { emptyList() },
        val bili: (String) -> List<SearchVideoItem> = { emptyList() },
        val details: Map<Long, SongItem> = emptyMap(),
        val qqSongs: Map<String, PlaylistImportEntry> = emptyMap()
    ) : PlaylistImportSearchSources {
        val neteaseQueries = mutableListOf<String>()
        val biliQueries = mutableListOf<String>()

        override suspend fun searchNetease(keyword: String): List<SongItem> {
            synchronized(neteaseQueries) { neteaseQueries += keyword }
            return netease(keyword)
        }

        override suspend fun searchBili(keyword: String): List<SearchVideoItem> {
            synchronized(biliQueries) { biliQueries += keyword }
            return bili(keyword)
        }

        override suspend fun loadNeteaseSongs(ids: List<Long>): List<SongItem> = ids.mapNotNull(details::get)

        override suspend fun loadBiliVideo(bvid: String, page: Int?): SongItem? =
            song(9L, "视频 $bvid${page?.let { " P$it" }.orEmpty()}", "UP").copy(channelId = "bilibili")

        override suspend fun loadQQSong(mid: String): PlaylistImportEntry? = qqSongs[mid]
    }

    @Test
    fun `a good netease hit is used without asking bilibili`() = runTest {
        val sources = FakeSources(netease = { listOf(song(1L, "晴天", "周杰伦"), song(2L, "晴天", "翻唱")) })
        val result = PlaylistImportMatcher(sources, pacingMs = 0L).matchEntry(PlaylistImportEntry("晴天", "周杰伦"))

        assertEquals(1L, result.best?.song?.id)
        assertEquals(ImportMatchSource.NETEASE, result.best?.source)
        assertEquals(ImportMatchConfidence.HIGH, result.best?.confidence)
        assertTrue(result.selectedByDefault)
        assertTrue(sources.biliQueries.isEmpty())
    }

    @Test
    fun `a weak netease hit falls back to bilibili`() = runTest {
        val sources = FakeSources(
            netease = { listOf(song(2L, "晴天", "某翻唱歌手")) },
            bili = { listOf(video(77L, "【周杰伦】晴天 官方MV", "杰威尔音乐")) }
        )
        val result = PlaylistImportMatcher(sources, pacingMs = 0L).matchEntry(PlaylistImportEntry("晴天", "周杰伦"))

        assertEquals(ImportMatchSource.BILIBILI, result.best?.source)
        assertEquals(77L, result.best?.song?.id)
        assertEquals("bilibili", result.best?.song?.channelId)
        // 网易云那条分数不够的也留作备选
        assertTrue(result.candidates.any { it.source == ImportMatchSource.NETEASE })
    }

    @Test
    fun `netease failure is reported and bilibili still answers`() = runTest {
        val sources = FakeSources(
            netease = { throw IOException("rate limited") },
            bili = { listOf(video(77L, "周杰伦 - 晴天", "音乐搬运")) }
        )
        val result = PlaylistImportMatcher(sources, pacingMs = 0L).matchEntry(PlaylistImportEntry("晴天", "周杰伦"))

        assertTrue(result.neteaseUnavailable)
        assertEquals(ImportMatchSource.BILIBILI, result.best?.source)
    }

    @Test
    fun `nothing usable leaves the entry unmatched but keeps candidates`() = runTest {
        val sources = FakeSources(
            netease = { listOf(song(5L, "江南", "林俊杰")) },
            bili = { listOf(video(6L, "完全无关的视频", "路人")) }
        )
        val result = PlaylistImportMatcher(sources, pacingMs = 0L).matchEntry(PlaylistImportEntry("晴天", "周杰伦"))

        assertNull(result.best)
        assertFalse(result.selectedByDefault)
        assertEquals(2, result.candidates.size)
    }

    @Test
    fun `a second query without brackets is tried when the first is weak`() = runTest {
        val sources = FakeSources(
            netease = { keyword -> if (keyword == "晴天 周杰伦") listOf(song(1L, "晴天", "周杰伦")) else emptyList() }
        )
        val entry = PlaylistImportEntry("晴天 (2003 录音室版)", "周杰伦")
        val result = PlaylistImportMatcher(sources, pacingMs = 0L).matchEntry(entry)

        assertEquals(listOf("晴天 (2003 录音室版) 周杰伦", "晴天 周杰伦"), sources.neteaseQueries)
        assertEquals(1L, result.best?.song?.id)
    }

    @Test
    fun `entries with a netease id skip searching`() = runTest {
        val sources = FakeSources(details = mapOf(186016L to song(186016L, "晴天", "周杰伦")))
        val results = ConcurrentHashMap<Int, ImportMatchResult>()
        PlaylistImportMatcher(sources, pacingMs = 0L).match(
            listOf(PlaylistImportEntry(title = "", neteaseSongId = 186016L), PlaylistImportEntry("", neteaseSongId = 404L))
        ) { index, result -> results[index] = result }

        assertTrue(results.getValue(0).best?.direct == true)
        assertEquals(100, results.getValue(0).best?.score)
        // 取不到详情又没有歌名，只能算没匹配上
        assertNull(results.getValue(1).best)
        assertTrue(sources.neteaseQueries.isEmpty())
    }

    @Test
    fun `resolved songs and bili links are imported directly`() = runTest {
        val resolved = song(3L, "收藏夹视频", "UP").copy(channelId = "bilibili")
        val matcher = PlaylistImportMatcher(FakeSources(), pacingMs = 0L)

        val fromFavorite = matcher.matchEntry(PlaylistImportEntry("收藏夹视频", resolvedSong = resolved))
        assertEquals(resolved, fromFavorite.best?.song)
        assertEquals(ImportMatchSource.BILIBILI, fromFavorite.best?.source)

        val fromLink = matcher.matchEntry(PlaylistImportEntry("", biliBvid = "BV1xx411c7mD"))
        assertEquals("视频 BV1xx411c7mD", fromLink.best?.song?.name)
        assertTrue(fromLink.best?.direct == true)
    }

    @Test
    fun `a qq song link is looked up then matched by name`() = runTest {
        val sources = FakeSources(
            netease = { listOf(song(1L, "晴天", "周杰伦")) },
            qqSongs = mapOf("mid1" to PlaylistImportEntry("晴天", "周杰伦", qqSongMid = "mid1"))
        )
        val result = PlaylistImportMatcher(sources, pacingMs = 0L)
            .matchEntry(PlaylistImportEntry("", qqSongMid = "mid1", raw = "https://y.qq.com/n/ryqq/songDetail/mid1"))

        assertEquals("晴天", result.entry.title)
        assertEquals("https://y.qq.com/n/ryqq/songDetail/mid1", result.entry.raw)
        assertEquals(1L, result.best?.song?.id)
        assertEquals(listOf("晴天 周杰伦"), sources.neteaseQueries)
    }

    @Test
    fun `netease is skipped for the rest of the run after repeated failures`() = runTest {
        val sources = FakeSources(
            netease = { throw IOException("blocked") },
            bili = { keyword -> listOf(video(keyword.hashCode().toLong(), keyword, "音乐搬运")) }
        )
        val entries = (1..12).map { PlaylistImportEntry("歌曲$it", "歌手$it") }
        val results = ConcurrentHashMap<Int, ImportMatchResult>()
        PlaylistImportMatcher(sources, pacingMs = 0L).match(entries) { index, result -> results[index] = result }

        assertEquals(12, results.size)
        assertTrue(results.values.all { it.neteaseUnavailable && it.best?.source == ImportMatchSource.BILIBILI })
        // 每首歌最多重试一次；认定被限流之后不再发请求
        assertTrue("queries=${sources.neteaseQueries.size}", sources.neteaseQueries.size < entries.size * 2)
    }

    @Test
    fun `a first ranked live cut with the right duration still sends the search to bilibili`() = runTest {
        val sources = FakeSources(
            netease = { listOf(song(5L, "晴天 (Live)", "周杰伦").copy(durationMs = 240_000L)) },
            bili = { listOf(video(77L, "【周杰伦】晴天 官方MV", "杰威尔音乐")) }
        )
        val entry = PlaylistImportEntry("晴天", "周杰伦", durationMs = 240_000L)
        val result = PlaylistImportMatcher(sources, pacingMs = 0L).matchEntry(entry)

        assertTrue(sources.biliQueries.isNotEmpty())
        assertEquals(ImportMatchSource.BILIBILI, result.best?.source)
        val live = result.candidates.single { it.source == ImportMatchSource.NETEASE }
        assertTrue("live=${live.score}", live.score <= IMPORT_VERSION_MISMATCH_CEILING)
        assertEquals(ImportMatchConfidence.LOW, live.confidence)
    }
}

internal fun song(id: Long, name: String, artist: String, durationMs: Long = 0L) = SongItem(
    id = id,
    name = name,
    artist = artist,
    album = "",
    albumId = 0L,
    durationMs = durationMs,
    coverUrl = "https://p1.music.126.net/$id.jpg",
    channelId = "netease",
    audioId = id.toString()
)

internal fun video(aid: Long, title: String, author: String, durationSec: Int = 240) = SearchVideoItem(
    aid = aid,
    bvid = "BV1xx411c7mD",
    titleHtml = title,
    titlePlain = title,
    author = author,
    mid = 1L,
    coverUrl = "https://i0.hdslb.com/$aid.jpg",
    durationSec = durationSec,
    play = 50_000L,
    pubdate = 0L
)
