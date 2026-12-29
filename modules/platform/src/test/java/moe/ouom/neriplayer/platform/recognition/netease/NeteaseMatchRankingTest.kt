package moe.ouom.neriplayer.platform.recognition.netease

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAudioMatch
import moe.ouom.neriplayer.platform.playlistimport.match.IMPORT_SCORE_HIGH
import moe.ouom.neriplayer.platform.playlistimport.match.IMPORT_SCORE_MEDIUM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseMatchRankingTest {

    @Test
    fun `both halves at the same position give high confidence`() {
        val match = match(1L, "晴空", startTimeMs = 40_000L)
        val tracks = rankNeteaseMatches(
            listOf(match),
            listOf(
                WindowMatches(0L, listOf(match.copy(startTimeMs = 40_040L))),
                WindowMatches(6_000L, listOf(match.copy(startTimeMs = 46_120L)))
            )
        )

        assertTrue(tracks.single().confidence >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `a lone hit that no half repeats stays low`() {
        val tracks = rankNeteaseMatches(
            listOf(match(1L, "碰巧像的歌", popularity = 60)),
            listOf(WindowMatches(0L, emptyList()), WindowMatches(4_000L, emptyList()))
        )

        assertTrue(tracks.single().confidence < IMPORT_SCORE_MEDIUM)
    }

    @Test
    fun `the same song at another position counts less than at the same one`() {
        val match = match(1L, "晴空", startTimeMs = 40_000L)
        fun confidence(secondStart: Long) =
            rankNeteaseMatches(listOf(match), listOf(WindowMatches(6_000L, listOf(match.copy(startTimeMs = secondStart)))))
                .single().confidence

        assertTrue(confidence(90_000L) < confidence(46_000L))
        assertTrue(confidence(90_000L) > rankNeteaseMatches(listOf(match), emptyList()).single().confidence)
    }

    @Test
    fun `a position the service did not give is no proof`() {
        val match = match(1L, "晴空", startTimeMs = null)
        val halves = listOf(WindowMatches(0L, listOf(match)), WindowMatches(6_000L, listOf(match)))

        assertTrue(rankNeteaseMatches(listOf(match), halves).single().confidence < IMPORT_SCORE_HIGH)
    }

    @Test
    fun `the well known original goes before versions that share its backing track`() {
        val tracks = rankNeteaseMatches(
            listOf(
                match(1L, "合集里的错误标题", popularity = 30),
                match(2L, "【AI 翻唱】光", popularity = 5),
                match(3L, "光", popularity = 100)
            ),
            halves = emptyList()
        )

        assertEquals(listOf("光", "【AI 翻唱】光", "合集里的错误标题"), tracks.map { it.title })
    }

    @Test
    fun `equal versions keep the order of the service`() {
        val songs = listOf(match(1L, "同一首", popularity = 100), match(2L, "同一首", popularity = 100))

        assertEquals(listOf(1L, 2L), rankNeteaseMatches(songs, emptyList()).map { it.neteaseSong?.id })
    }

    private fun match(id: Long, name: String, startTimeMs: Long? = 0L, popularity: Int = 0) = NeteaseAudioMatch(
        song = SongItem(
            id = id,
            name = name,
            artist = "歌手",
            album = "专辑",
            albumId = 0L,
            durationMs = 200_000L,
            coverUrl = null,
            channelId = "netease"
        ),
        startTimeMs = startTimeMs,
        popularity = popularity
    )
}
