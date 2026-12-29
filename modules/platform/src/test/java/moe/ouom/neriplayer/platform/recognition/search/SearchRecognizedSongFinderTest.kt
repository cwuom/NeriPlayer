package moe.ouom.neriplayer.platform.recognition.search

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnrichSources
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnricher
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.playlistimport.match.PlaylistImportSearchSources
import moe.ouom.neriplayer.platform.recognition.RecognitionBusyException
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRecognizedSongFinderTest {
    private val track = RecognizedTrack("晴天", "周杰伦", durationMs = 269_000L, confidence = 90)
    private val qqQueries = mutableListOf<String>()

    @Test
    fun `a song on netease is taken from there`() = runTest {
        val matches = finder(netease = { listOf(song(1L, "晴天", "周杰伦")) }, bili = { error("not needed") }).find(track).matches

        assertEquals(1L, matches.first().song.id)
        assertEquals(ImportMatchSource.NETEASE, matches.first().source)
        assertTrue("songs with a cover need no lookup", qqQueries.isEmpty())
    }

    @Test
    fun `a video gets the real title, artist and cover`() = runTest {
        val matches = finder(bili = { listOf(video(77L, "【周杰伦】晴天 官方MV"), video(78L, "周杰伦《晴天》现场")) }).find(track).matches

        val best = matches.first()
        assertEquals(ImportMatchSource.BILIBILI, best.source)
        assertEquals("晴天", best.song.customName)
        assertEquals("周杰伦", best.song.customArtist)
        assertEquals(QQ_COVER, best.song.customCoverUrl)
        assertEquals("the cover is looked up once", 1, qqQueries.size)
    }

    @Test
    fun `a cover given by the recogniser is used as it is`() = runTest {
        val matches = finder(bili = { listOf(video(77L, "【周杰伦】晴天 官方MV")) })
            .find(track.copy(coverUrl = "https://covers.example/1.jpg")).matches

        assertEquals("https://covers.example/1.jpg", matches.first().song.customCoverUrl)
        assertTrue(qqQueries.isEmpty())
    }

    @Test
    fun `unrelated results leave nothing`() = runTest {
        assertTrue(finder(bili = { listOf(video(6L, "完全无关的视频")) }).find(track).matches.isEmpty())
    }

    @Test
    fun `a search without an answer is reported`() = runTest {
        val offline = finder(netease = { throw IOException("offline") }, bili = { throw IOException("down") })
        val failure = runCatching { offline.find(track) }.exceptionOrNull()
        assertTrue("$failure", failure is IOException && failure !is RecognitionBusyException)
    }

    @Test
    fun `a limited search is not repeated and the other platform still helps`() = runTest {
        var asked = 0
        val limited: suspend (String) -> List<SongItem> = {
            asked++
            throw NeteaseThrottledException(406, "操作频繁")
        }
        assertTrue(runCatching { finder(netease = limited).find(track) }.exceptionOrNull() is RecognitionBusyException)
        assertEquals(1, asked)

        val found = finder(netease = limited, bili = { listOf(video(77L, "【周杰伦】晴天 官方MV")) }).find(track)
        assertEquals(ImportMatchSource.BILIBILI, found.matches.first().source)
        assertTrue("限流要说出去，好让外面别再问", found.limited)
    }

    @Test
    fun `a cover that takes too long does not lose the songs already found`() = runTest {
        val matches = finder(bili = { listOf(video(77L, "【周杰伦】晴天 官方MV")) }, qq = { awaitCancellation() }).find(track).matches

        assertEquals(77L, matches.single().song.id)
        assertEquals("先用视频自己的封面", null, matches.single().song.customCoverUrl)
    }

    /** 外面的时限先开始算，机器忙时里面会晚一点才动手 */
    @Test
    fun `a late start does not lose a song found at the last moment`() = runTest {
        var isFirst = true
        val slow = finder(
            bili = {
                if (isFirst) delay(7_500)
                isFirst = false
                listOf(video(77L, "【周杰伦】晴天 官方MV"))
            },
            qq = { awaitCancellation() }
        )
        val found = withTimeoutOrNull(songLookupTimeout) {
            delay(600)
            slow.find(track)
        }
        assertEquals(77L, found?.matches?.single()?.song?.id)
    }

    @Test
    fun `stopping while a cover is looked up ends the lookup`() = runTest {
        val asked = CompletableDeferred<Unit>()
        val slow = finder(bili = { listOf(video(77L, "【周杰伦】晴天 官方MV")) }, qq = { asked.complete(Unit); awaitCancellation() })
        var found = false
        val lookup = launch {
            slow.find(track)
            found = true
        }
        asked.await()
        lookup.cancelAndJoin()
        assertFalse(found)
    }

    @Test
    fun `a search that hangs counts as no answer`() = runTest {
        val failure = runCatching { finder(netease = { awaitCancellation() }).find(track) }.exceptionOrNull()
        assertTrue("$failure", failure is IOException && failure !is RecognitionBusyException)
    }

    private fun finder(
        netease: suspend (String) -> List<SongItem> = { emptyList() },
        bili: suspend (String) -> List<SearchVideoItem> = { emptyList() },
        qq: suspend () -> Unit = {}
    ) = SearchRecognizedSongFinder(
        sources = object : PlaylistImportSearchSources {
            override suspend fun searchNetease(keyword: String) = netease(keyword)
            override suspend fun searchBili(keyword: String) = bili(keyword)
            override suspend fun loadNeteaseSongs(ids: List<Long>): List<SongItem> = error("no direct songs here")
            override suspend fun loadBiliVideo(bvid: String, page: Int?): SongItem = error("no direct videos here")
            override suspend fun loadQQSong(mid: String): PlaylistImportEntry = error("no QQ links here")
        },
        enricher = PlaylistImportEnricher(object : PlaylistImportEnrichSources {
            override suspend fun searchQQ(keyword: String): List<SongSearchInfo> {
                qqQueries += keyword
                qq()
                return listOf(
                    SongSearchInfo(
                        id = "mid",
                        songName = "晴天",
                        singer = "周杰伦",
                        duration = "4:29",
                        source = MusicPlatform.QQ_MUSIC,
                        albumName = "叶惠美",
                        coverUrl = QQ_COVER
                    )
                )
            }

            override suspend fun matchLyrics(
                request: EditableLyricMatchRequest,
                source: EditableLyricMatchSource
            ): List<RankedEditableLyricMatch> = error("lyrics are loaded when the song plays")
        })
    )

    private fun song(id: Long, name: String, artist: String) = SongItem(
        id = id,
        name = name,
        artist = artist,
        album = "叶惠美",
        albumId = 0L,
        durationMs = 269_000L,
        coverUrl = "https://p1.music.126.net/a.jpg",
        channelId = "netease"
    )

    private fun video(id: Long, title: String) = SearchVideoItem(
        aid = id,
        bvid = "BV$id",
        titleHtml = title,
        titlePlain = title,
        author = "音乐搬运",
        mid = 1L,
        coverUrl = "https://i0.hdslb.com/$id.jpg",
        durationSec = 269,
        play = 1L,
        pubdate = 0L
    )

    private companion object {
        const val QQ_COVER = "https://y.qq.com/cover.jpg"
    }
}
