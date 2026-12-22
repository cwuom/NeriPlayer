package moe.ouom.neriplayer.platform.completion

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongCompletionFinderTest {
    private val sources = FakeSources()
    private val finder = SongCompletionFinder(sources)

    private fun video(title: String, uploader: String = "搬运工", seconds: Int = 269) =
        SongCompletionQuery(title, uploader, seconds * 1_000L, isVideo = true)

    private fun tracks(query: SongCompletionQuery) = runBlocking { finder.findTracks(query) }

    private fun lyrics(query: SongCompletionQuery, track: CompletedTrack) = runBlocking { finder.findLyrics(query, track, preferWordTimed = true) }

    @Test
    fun `the song is recognised by its name and singer and one search is enough`() {
        sources.results += listOf(
            info("1", "晴天", "周杰伦", "4:29", cover = null),
            info("2", "晴天 (Live)", "周杰伦", "4:40"),
            info("3", "天", "周杰伦", "4:29"),
            info("9", "晴天", "周杰伦", "4:29", MusicPlatform.QQ_MUSIC, cover = "https://qq/cover.jpg")
        )

        val found = tracks(video("周杰伦《晴天》MV 官方完整版 4K"))

        assertEquals(CompletedTrack("晴天", "周杰伦", "https://qq/cover.jpg", 269_000L, EditableLyricMatchConfidence.HIGH), found.first())
        assertEquals(listOf("晴天 周杰伦"), sources.searches)
        assertTrue(found.drop(1).none { it.confidence == EditableLyricMatchConfidence.HIGH })
    }

    @Test
    fun `a song by someone the video does not mention has to be confirmed`() {
        sources.results += info("1", "晴天", "别的人", "4:29")

        val found = tracks(video("【无损】晴天"))

        assertEquals(EditableLyricMatchConfidence.LOW, found.single().confidence)
        assertTrue(sources.searches.size > 1)
    }

    @Test
    fun `the singer of a cover is the uploader and it is never chosen without asking`() {
        sources.results += info("1", "晴天", "周杰伦", "4:29")

        val found = tracks(video("【翻唱】晴天 - 周杰伦", uploader = "小明"))

        assertEquals("小明", found.single().artist)
        assertEquals(EditableLyricMatchConfidence.MEDIUM, found.single().confidence)
    }

    @Test
    fun `short names hidden inside other words are not trusted`() {
        sources.results += info("1", "天", "周杰伦", "4:29")

        assertNotEquals(EditableLyricMatchConfidence.HIGH, tracks(video("周杰伦《晴天》")).firstOrNull()?.confidence)
    }

    @Test
    fun `songs that already have a name are not searched`() {
        val query = SongCompletionQuery("晴天", "周杰伦", 269_000L, isVideo = false)

        assertEquals(listOf(CompletedTrack("晴天", "周杰伦", null, 269_000L)), tracks(query))
        assertTrue(sources.searches.isEmpty())
    }

    @Test
    fun `lyrics that fit the audio are used as they are`() {
        val query = video("周杰伦《晴天》")
        sources.lyrics = { listOf(match("a", "[00:01.00]故事的小黄花")) }

        val found = lyrics(query, CompletedTrack("晴天", "周杰伦", null, 260_000L)).single()

        assertTrue(found.timelineFits)
        assertEquals(listOf(269_000L), sources.requests.map { it.durationMs })
        assertTrue(found.lyrics.contains("故事的小黄花"))
    }

    @Test
    fun `the people who made the song are not part of its lyrics`() {
        val credits = "[00:00.00]作词：方文山\n[00:01.00]录音工程：杨瑞代（Alfa Studio）\n[00:02.00]混音工程：杨大纬（杨大纬录音工作室）\n"
        val found = match("a", credits + "[00:20.00]故事的小黄花\n[00:24.00]你说：再见")
        sources.lyrics = { listOf(found.copy(candidate = found.candidate.copy(translatedLyrics = credits + "[00:20.00]The little yellow flower"))) }

        val lyrics = lyrics(video("周杰伦《晴天》"), CompletedTrack("晴天", "周杰伦", null, 269_000L)).single()

        assertEquals("[00:20.00]故事的小黄花\n[00:24.00]你说：再见", lyrics.lyrics)
        assertEquals("[00:20.00]The little yellow flower", lyrics.translatedLyrics)
    }

    @Test
    fun `a video with an intro falls back to the length of the song`() {
        val track = CompletedTrack("晴天", "周杰伦", null, 269_000L)
        sources.lyrics = { if (it.durationMs == 269_000L) listOf(match("a", "[00:01.00]故事的小黄花")) else emptyList() }

        val found = lyrics(video("周杰伦《晴天》", seconds = 330), track).single()

        assertFalse(found.timelineFits)
        assertEquals(listOf(330_000L, 269_000L), sources.requests.map { it.durationMs })
    }

    @Test
    fun `empty overflowing and repeated lyrics are dropped`() {
        sources.lyrics = {
            listOf(
                match("a", " "),
                match("b", "[09:01.00]太长", fit = EditableLyricTimelineFit.OVERFLOWS),
                match("c", "[00:01.00]故事"),
                match("d", "[00:01.00]故事")
            )
        }

        assertEquals(listOf("c"), lyrics(video("晴天"), CompletedTrack("晴天", "周杰伦", null)).map { it.sourceSongId })
        assertTrue(lyrics(video("晴天"), CompletedTrack(" ", "", null)).isEmpty())
    }

    private fun info(
        id: String, name: String, singer: String, duration: String,
        source: MusicPlatform = MusicPlatform.CLOUD_MUSIC, cover: String? = "https://cover/$id.jpg"
    ) = SongSearchInfo(id, name, singer, duration, source, null, cover)

    private fun match(id: String, lyrics: String, fit: EditableLyricTimelineFit = EditableLyricTimelineFit.FITS) = RankedEditableLyricMatch(
        candidate = EditableLyricMatchCandidate(id, EditableLyricMatchSource.KUGOU, "晴天", "周杰伦", lyrics = lyrics),
        score = 100,
        durationDeltaMs = 0L,
        confidence = EditableLyricMatchConfidence.HIGH,
        timelineFit = fit
    )

    private class FakeSources : SongCompletionSources {
        val results = ArrayList<SongSearchInfo>()
        val searches = ArrayList<String>()
        val requests = ArrayList<EditableLyricMatchRequest>()
        var lyrics: (EditableLyricMatchRequest) -> List<RankedEditableLyricMatch> = { emptyList() }

        override suspend fun search(keyword: String): List<SongSearchInfo> {
            searches += keyword
            return results
        }

        override suspend fun matchLyrics(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> {
            requests += request
            return lyrics(request)
        }
    }
}
