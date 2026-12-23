package moe.ouom.neriplayer.platform.playlistimport.enrich

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistImportEnricherTest {
    private class FakeSources(
        val qq: (String) -> List<SongSearchInfo> = { emptyList() },
        val lyrics: (EditableLyricMatchSource) -> List<RankedEditableLyricMatch> = { emptyList() }
    ) : PlaylistImportEnrichSources {
        val qqQueries = mutableListOf<String>()
        val lyricRequests = mutableListOf<Pair<EditableLyricMatchSource, EditableLyricMatchRequest>>()

        override suspend fun searchQQ(keyword: String): List<SongSearchInfo> {
            qqQueries += keyword
            return qq(keyword)
        }

        override suspend fun matchLyrics(
            request: EditableLyricMatchRequest,
            source: EditableLyricMatchSource
        ): List<RankedEditableLyricMatch> {
            lyricRequests += source to request
            return lyrics(source)
        }
    }

    private val biliSong = SongItem(
        id = 77L,
        name = "【周杰伦】晴天 官方MV",
        artist = "杰威尔音乐",
        album = "Bilibili||BV1xx411c7mD",
        albumId = 0L,
        durationMs = 270_000L,
        coverUrl = "https://i0.hdslb.com/video.jpg",
        channelId = "bilibili",
        audioId = "77"
    )
    private val neteaseSong = biliSong.copy(id = 1L, name = "晴天", artist = "周杰伦", channelId = "netease", album = "叶惠美")

    private fun candidate(song: SongItem, direct: Boolean = false) = ImportMatchCandidate(
        song = song,
        source = if (song.channelId == "netease") ImportMatchSource.NETEASE else ImportMatchSource.BILIBILI,
        score = 80,
        reading = PlaylistImportReading("晴天", "周杰伦"),
        direct = direct
    )

    private fun qqSong(name: String, singer: String, cover: String? = "https://y.qq.com/cover.jpg") =
        SongSearchInfo(
            id = "mid-$name-$singer",
            songName = name,
            singer = singer,
            duration = "4:29",
            source = MusicPlatform.QQ_MUSIC,
            albumName = "叶惠美",
            coverUrl = cover
        )

    private fun lyricMatch(
        source: EditableLyricMatchSource,
        lyrics: String = "[00:01.00]故事的小黄花",
        fit: EditableLyricTimelineFit = EditableLyricTimelineFit.FITS
    ) = RankedEditableLyricMatch(
        candidate = EditableLyricMatchCandidate(
            id = "lyric-$source",
            source = source,
            title = "晴天",
            artist = "周杰伦",
            lyrics = lyrics,
            translatedLyrics = "[00:01.00]translation"
        ),
        score = 90,
        durationDeltaMs = 0L,
        confidence = EditableLyricMatchConfidence.HIGH,
        timelineFit = fit
    )

    @Test
    fun `bili match takes cover and canonical names from qq music`() = runTest {
        val sources = FakeSources(qq = { listOf(qqSong("晴天", "某翻唱"), qqSong("晴天", "周杰伦")) })
        val metadata = PlaylistImportEnricher(sources, pacingMs = 0L)
            .findMetadata(PlaylistImportEntry("晴天", "周杰伦"), candidate(biliSong))!!

        assertEquals("晴天", metadata.title)
        assertEquals("周杰伦", metadata.artist)
        assertEquals("https://y.qq.com/cover.jpg", metadata.coverUrl)
        assertEquals("mid-晴天-周杰伦", metadata.qqSongMid)
        assertEquals(listOf("晴天 周杰伦"), sources.qqQueries)
    }

    @Test
    fun `a cover that came with the playlist is used without searching`() = runTest {
        val sources = FakeSources()
        val entry = PlaylistImportEntry("晴天", "周杰伦", coverUrl = "https://y.qq.com/from-playlist.jpg")
        val metadata = PlaylistImportEnricher(sources, pacingMs = 0L).findMetadata(entry, candidate(biliSong))!!

        assertEquals("https://y.qq.com/from-playlist.jpg", metadata.coverUrl)
        assertTrue(sources.qqQueries.isEmpty())
    }

    @Test
    fun `netease matches and pasted videos are left alone`() = runTest {
        val sources = FakeSources(qq = { listOf(qqSong("晴天", "周杰伦")) })
        val enricher = PlaylistImportEnricher(sources, pacingMs = 0L)
        val entry = PlaylistImportEntry("晴天", "周杰伦")

        assertNull(enricher.findMetadata(entry, candidate(neteaseSong)))
        assertNull(enricher.findMetadata(entry, candidate(biliSong, direct = true)))
        assertNull(enricher.findLyrics(entry, candidate(neteaseSong), metadata = null))
        assertNull(enricher.findLyrics(entry, candidate(biliSong, direct = true), metadata = null))
        assertTrue(sources.qqQueries.isEmpty())
        assertTrue(sources.lyricRequests.isEmpty())
    }

    @Test
    fun `a netease song without a cover borrows one`() = runTest {
        val sources = FakeSources(qq = { listOf(qqSong("晴天", "周杰伦")) })
        val coverless = neteaseSong.copy(coverUrl = null)
        val metadata = PlaylistImportEnricher(sources, pacingMs = 0L)
            .findMetadata(PlaylistImportEntry("晴天", "周杰伦"), candidate(coverless))
        val enriched = applyImportEnrichment(coverless, metadata, lyrics = null)

        assertEquals("https://y.qq.com/cover.jpg", enriched.coverUrl)
        assertNull(enriched.customName)
        assertNull(enriched.customCoverUrl)
    }

    @Test
    fun `title only entries need the artist to show up in the video`() {
        val entry = PlaylistImportEntry("晴天")
        val results = listOf(qqSong("晴天", "周杰伦"))

        assertEquals("周杰伦", pickImportQQMetadata(entry, candidate(biliSong), results)?.artist)
        val coverVideo = biliSong.copy(name = "晴天 翻唱", artist = "路人甲")
        assertNull(pickImportQQMetadata(entry, candidate(coverVideo), results))
    }

    @Test
    fun `weak qq results and failures give no metadata`() = runTest {
        val entry = PlaylistImportEntry("晴天", "周杰伦")
        val weak = FakeSources(qq = { listOf(qqSong("江南", "林俊杰")) })
        assertNull(PlaylistImportEnricher(weak, pacingMs = 0L).findMetadata(entry, candidate(biliSong)))

        val failing = FakeSources(qq = { throw IOException("offline") })
        assertNull(PlaylistImportEnricher(failing, pacingMs = 0L).findMetadata(entry, candidate(biliSong)))
    }

    @Test
    fun `lyrics come from kugou first`() = runTest {
        val sources = FakeSources(lyrics = { source -> listOf(lyricMatch(source)) })
        val lyrics = PlaylistImportEnricher(sources, pacingMs = 0L)
            .findLyrics(PlaylistImportEntry("晴天", "周杰伦"), candidate(biliSong), metadata = null)!!

        assertEquals(EditableLyricMatchSource.KUGOU, lyrics.source)
        assertEquals(listOf(EditableLyricMatchSource.KUGOU), sources.lyricRequests.map { it.first })
        // 时间轴要对得上实际播放的视频
        assertEquals(270_000L, sources.lyricRequests.single().second.durationMs)
        assertTrue(lyrics.lyric.contains("故事的小黄花"))
        assertTrue(lyrics.translatedLyric!!.contains("translation"))
    }

    @Test
    fun `qq music fills in when kugou has nothing usable`() = runTest {
        val sources = FakeSources(
            lyrics = { source ->
                when (source) {
                    EditableLyricMatchSource.KUGOU ->
                        listOf(lyricMatch(source, fit = EditableLyricTimelineFit.OVERFLOWS))
                    else -> listOf(lyricMatch(source))
                }
            }
        )
        val metadata = ImportTrackMetadata("晴天", "周杰伦", coverUrl = null)
        val lyrics = PlaylistImportEnricher(sources, pacingMs = 0L)
            .findLyrics(PlaylistImportEntry("晴天"), candidate(biliSong), metadata)!!

        assertEquals(EditableLyricMatchSource.QQ_MUSIC, lyrics.source)
        assertEquals(
            listOf(EditableLyricMatchSource.KUGOU, EditableLyricMatchSource.QQ_MUSIC),
            sources.lyricRequests.map { it.first }
        )
        assertEquals("周杰伦", sources.lyricRequests.first().second.artistName)
    }

    @Test
    fun `lyrics are not guessed without an artist`() = runTest {
        val sources = FakeSources(lyrics = { source -> listOf(lyricMatch(source)) })
        val lyrics = PlaylistImportEnricher(sources, pacingMs = 0L)
            .findLyrics(PlaylistImportEntry("晴天"), candidate(biliSong), metadata = null)

        assertNull(lyrics)
        assertTrue(sources.lyricRequests.isEmpty())
    }

    @Test
    fun `enrichment overlays bili songs and keeps the originals`() {
        val metadata = ImportTrackMetadata("晴天", "周杰伦", "https://y.qq.com/cover.jpg", qqSongMid = "mid1")
        val lyrics = ImportTrackLyrics("[00:01.00]词", null, EditableLyricMatchSource.QQ_MUSIC, "mid1")
        val enriched = applyImportEnrichment(biliSong, metadata, lyrics, now = 1_000L)

        assertEquals("晴天", enriched.customName)
        assertEquals("周杰伦", enriched.customArtist)
        assertEquals("https://y.qq.com/cover.jpg", enriched.customCoverUrl)
        assertEquals(biliSong.name, enriched.originalName)
        assertEquals(biliSong.artist, enriched.originalArtist)
        assertEquals(biliSong.coverUrl, enriched.originalCoverUrl)
        // 音源本身不能动，否则就播不了了
        assertEquals(biliSong.name, enriched.name)
        assertEquals(biliSong.album, enriched.album)
        assertEquals("[00:01.00]词", enriched.matchedLyric)
        assertEquals(MusicPlatform.QQ_MUSIC, enriched.matchedLyricSource)
        assertEquals("mid1", enriched.matchedSongId)
        assertEquals(true, enriched.lyricSyncEdited)
        assertEquals(1_000L, enriched.lyricSyncRevision)
    }

    @Test
    fun `kugou lyrics carry no platform tag and nothing changes without results`() {
        val lyrics = ImportTrackLyrics("[00:01.00]词", "[00:01.00]译", EditableLyricMatchSource.KUGOU, "hash")
        val enriched = applyImportEnrichment(biliSong, metadata = null, lyrics = lyrics, now = 5L)

        assertNull(enriched.matchedLyricSource)
        assertNull(enriched.matchedSongId)
        assertEquals("[00:01.00]译", enriched.matchedTranslatedLyric)
        assertNull(enriched.customName)
        assertEquals(biliSong, applyImportEnrichment(biliSong, null, null))
        assertEquals(neteaseSong, applyImportEnrichment(neteaseSong, ImportTrackMetadata("x", "y", "z"), lyrics))
    }

    @Test
    fun `lyric text is normalised and unparseable text is kept`() {
        assertTrue(normalizeImportLyricText("[00:01.00]故事的小黄花\n[00:05.00]从出生那年就飘着").contains("故事的小黄花"))
        assertEquals("纯文本歌词", normalizeImportLyricText("  纯文本歌词  ").trim())
    }

    @Test
    fun `lines without word timing are still there when the lyrics are read again`() {
        val mixed = normalizeImportLyricText("[1000,1000](1000,500,0)ab(1500,500,0)cd\n[61230,770]hello")

        assertEquals(listOf("abcd" to 1_000L, "hello" to 61_230L), parseNeteaseLyricsAuto(mixed).map { it.text to it.startTimeMs })
    }

    @Test
    fun `an ambiguous line tries the matched reading first and then the other one`() = runTest {
        // 「周杰伦 - 晴天」单独一行分不清先后：主读法把歌手当成了歌名
        val entry = PlaylistImportEntry(
            title = "周杰伦",
            artist = "晴天",
            alternatives = listOf(PlaylistImportReading("晴天", "周杰伦"))
        )
        lateinit var sources: FakeSources
        sources = FakeSources(
            lyrics = { source ->
                val asked = sources.lyricRequests.last().second
                if (asked.trackName == "晴天" && asked.artistName == "周杰伦") listOf(lyricMatch(source)) else emptyList()
            }
        )
        val enricher = PlaylistImportEnricher(sources, pacingMs = 0L)

        val matchedSwapped = candidate(biliSong)
        assertEquals(
            listOf(PlaylistImportReading("晴天", "周杰伦"), PlaylistImportReading("周杰伦", "晴天")),
            importLyricReadings(entry, matchedSwapped, metadata = null)
        )
        assertNotNull(enricher.findLyrics(entry, matchedSwapped, metadata = null))
        assertEquals(listOf("晴天"), sources.lyricRequests.map { it.second.trackName })

        sources.lyricRequests.clear()
        val matchedPrimary = matchedSwapped.copy(reading = entry.primaryReading)
        val lyrics = enricher.findLyrics(entry, matchedPrimary, metadata = null)
        assertEquals(EditableLyricMatchSource.KUGOU, lyrics?.source)
        assertEquals(listOf("周杰伦", "晴天"), sources.lyricRequests.map { it.second.trackName })
    }
}
