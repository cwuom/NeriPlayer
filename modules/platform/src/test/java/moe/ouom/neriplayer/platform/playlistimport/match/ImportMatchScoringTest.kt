package moe.ouom.neriplayer.platform.playlistimport.match

import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportMatchScoringTest {
    private fun track(title: String, artist: String, durationMs: Long = 0L, album: String = "") =
        ImportTrackCandidate(title, artist, album, durationMs)

    private fun video(title: String, author: String, durationSec: Int = 240, play: Long = 100_000L) =
        SearchVideoItem(
            aid = title.hashCode().toLong(),
            bvid = "BV1xx411c7mD",
            titleHtml = title,
            titlePlain = title,
            author = author,
            mid = 1L,
            coverUrl = "",
            durationSec = durationSec,
            play = play,
            pubdate = 0L
        )

    @Test
    fun `exact title and artist reach high confidence`() {
        val score = scoreImportTrack(PlaylistImportEntry("晴天", "周杰伦"), track("晴天", "周杰伦")).score

        assertTrue("score=$score", score >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `traditional and simplified spellings match`() {
        val score = scoreImportTrack(PlaylistImportEntry("擱淺", "周杰倫"), track("搁浅", "周杰伦")).score

        assertTrue("score=$score", score >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `wrong artist stays below the netease accept line`() {
        val score = scoreImportTrack(PlaylistImportEntry("晴天", "周杰伦"), track("晴天", "某翻唱歌手")).score

        assertTrue("score=$score", score < IMPORT_NETEASE_ACCEPT_SCORE)
    }

    @Test
    fun `a version written after the artist is honoured`() {
        val entry = PlaylistImportEntry("晴天", "周杰伦 (Live)")
        val studio = scoreImportTrack(entry, track("晴天", "周杰伦"))
        val live = scoreImportTrack(entry, track("晴天 (Live)", "周杰伦"))

        assertTrue("studio=${studio.score}", studio.score < IMPORT_NETEASE_ACCEPT_SCORE)
        assertTrue(studio.versionMismatch)
        assertTrue("live=${live.score}", live.score >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `duration and album do not make up for a different artist`() {
        val entry = PlaylistImportEntry("晴天", "周杰伦", album = "叶惠美", durationMs = 270_000L)
        val cover = scoreImportTrack(entry, track("晴天", "某翻唱歌手", durationMs = 270_000L, album = "叶惠美"))

        assertTrue(cover.artistUnconfirmed)
        assertTrue("score=${cover.score}", cover.score in IMPORT_MIN_CANDIDATE_SCORE..IMPORT_UNCONFIRMED_ARTIST_CEILING)
        // 合唱里有一位对得上就够了
        val duet = scoreImportTrack(entry, track("晴天", "某歌手/周杰伦", durationMs = 270_000L))
        assertEquals(false, duet.artistUnconfirmed)
    }

    @Test
    fun `a track without an artist is only offered for confirmation`() {
        val unsigned = track("晴天", "", durationMs = 270_000L)
        val entry = PlaylistImportEntry("晴天", "周杰伦", durationMs = 270_000L)
        val score = scoreImportTrack(entry, unsigned).score
        assertTrue("score=$score", score in IMPORT_MIN_CANDIDATE_SCORE..IMPORT_UNCONFIRMED_ARTIST_CEILING)

        // 原文也没写歌手时没有可核对的，按歌名打分
        val titleOnly = scoreImportTrack(PlaylistImportEntry("晴天", ""), unsigned).score
        assertTrue("titleOnly=$titleOnly", titleOnly >= IMPORT_NETEASE_ACCEPT_SCORE)
    }

    @Test
    fun `a live version loses to the studio version unless asked for`() {
        val studioEntry = PlaylistImportEntry("晴天", "周杰伦")
        val studio = scoreImportTrack(studioEntry, track("晴天", "周杰伦")).score
        val live = scoreImportTrack(studioEntry, track("晴天 (Live)", "周杰伦")).score
        assertTrue("studio=$studio live=$live", studio > live)

        val liveEntry = PlaylistImportEntry("晴天 (Live)", "周杰伦")
        val liveWanted = scoreImportTrack(liveEntry, track("晴天 (Live)", "周杰伦")).score
        val studioForLive = scoreImportTrack(liveEntry, track("晴天", "周杰伦")).score
        assertTrue("liveWanted=$liveWanted studioForLive=$studioForLive", liveWanted > studioForLive)
    }

    @Test
    fun `duration far off lowers the score`() {
        val entry = PlaylistImportEntry("晴天", "周杰伦", durationMs = 269_000L)
        val close = scoreImportTrack(entry, track("晴天", "周杰伦", 270_000L)).score
        val far = scoreImportTrack(entry, track("晴天", "周杰伦", 120_000L)).score

        assertTrue("close=$close far=$far", close > far)
    }

    @Test
    fun `the swapped reading wins when the order was guessed wrong`() {
        val entry = PlaylistImportEntry(
            title = "Coldplay",
            artist = "Yellow",
            alternatives = listOf(PlaylistImportReading("Yellow", "Coldplay"))
        )
        val match = scoreImportTrack(entry, track("Yellow", "Coldplay"))

        assertEquals(PlaylistImportReading("Yellow", "Coldplay"), match.reading)
        assertTrue("score=${match.score}", match.score >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `title only text is capped unless the candidate explains all of it`() {
        val titleOnly = scoreImportTrack(PlaylistImportEntry("晴天"), track("晴天", "周杰伦")).score
        assertTrue("titleOnly=$titleOnly", titleOnly in IMPORT_NETEASE_ACCEPT_SCORE..IMPORT_SCORE_HIGH)

        val freeText = scoreImportTrack(PlaylistImportEntry("晴天 周杰伦"), track("晴天", "周杰伦")).score
        assertTrue("freeText=$freeText", freeText >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `unrelated songs score low`() {
        val score = scoreImportTrack(PlaylistImportEntry("晴天", "周杰伦"), track("江南", "林俊杰")).score

        assertTrue("score=$score", score < IMPORT_MIN_CANDIDATE_SCORE)
    }

    @Test
    fun `version markers match ascii words but not substrings`() {
        assertTrue(importVersionMarkers("晴天 (Live)").isNotEmpty())
        assertTrue(importVersionMarkers("晴天 伴奏").isNotEmpty())
        assertTrue(importVersionMarkers("Alive").isEmpty())
        assertTrue(importVersionMarkers("Remixed Feelings").isEmpty())
    }

    @Test
    fun `a note is about the version only when nothing else is written`() {
        listOf("Live", "2019 Live", "钢琴版", "完整版", "Piano Ver.", "Club Mix", "TV Size", "feat. 某人")
            .forEach { assertTrue(it, isImportVersionNote(it)) }
        listOf("钢琴人", "Alive", "Forever", "Piano Man", "Featherlight", "1999", "")
            .forEach { assertFalse(it, isImportVersionNote(it)) }
    }

    @Test
    fun `bili video with title and artist is accepted`() {
        val entry = PlaylistImportEntry("晴天", "周杰伦")
        val score = scoreImportBiliVideo(entry, video("【周杰伦】晴天 官方MV 高清", "杰威尔音乐")).score

        assertTrue("score=$score", score >= IMPORT_BILI_ACCEPT_SCORE)
    }

    @Test
    fun `bili compilations and tutorials are penalised`() {
        val entry = PlaylistImportEntry("晴天", "周杰伦")
        val official = scoreImportBiliVideo(entry, video("周杰伦 - 晴天", "音乐搬运")).score
        val medley = scoreImportBiliVideo(entry, video("周杰伦 晴天 等100首合集串烧", "音乐搬运", durationSec = 3_600)).score
        val lesson = scoreImportBiliVideo(entry, video("周杰伦 晴天 吉他教学", "吉他老师")).score

        assertTrue("official=$official medley=$medley", official > medley)
        assertTrue("official=$official lesson=$lesson", official > lesson)
        assertTrue("medley=$medley", medley < IMPORT_BILI_ACCEPT_SCORE)
    }

    @Test
    fun `bili video without the title is rejected`() {
        val score = scoreImportBiliVideo(PlaylistImportEntry("晴天", "周杰伦"), video("周杰伦 七里香", "音乐搬运")).score

        assertTrue("score=$score", score < IMPORT_BILI_ACCEPT_SCORE)
    }

    @Test
    fun `best candidate prefers acceptable bili then weak netease`() {
        fun candidate(source: ImportMatchSource, score: Int) = ImportMatchCandidate(
            song = video("x", "y").toImportSongItem(),
            source = source,
            score = score,
            reading = PlaylistImportReading("x", "y")
        )
        val weakNetease = candidate(ImportMatchSource.NETEASE, 55)
        val goodBili = candidate(ImportMatchSource.BILIBILI, 70)
        val weakBili = candidate(ImportMatchSource.BILIBILI, 50)

        assertEquals(goodBili, pickBestCandidate(weakNetease, goodBili))
        assertEquals(weakNetease, pickBestCandidate(weakNetease, weakBili))
        assertEquals(weakBili, pickBestCandidate(null, weakBili))
        assertEquals(null, pickBestCandidate(candidate(ImportMatchSource.NETEASE, 20), candidate(ImportMatchSource.BILIBILI, 30)))
    }

    @Test
    fun `fallback query drops brackets and extra artists`() {
        assertEquals("晴天 周杰伦", importFallbackQuery(PlaylistImportEntry("晴天 (Live)", "周杰伦/杨瑞代")))
        assertEquals(null, importFallbackQuery(PlaylistImportEntry("晴天", "周杰伦")))
    }

    @Test
    fun `rearranged editions of a song stay below the accept line`() {
        val entry = PlaylistImportEntry(title = "七里香", artist = "周杰伦")

        listOf("七里香 (女声版)", "七里香 (原唱 周杰伦)", "七里香(变调版)", "七里香 (抖音版)").forEach { title ->
            val score = scoreImportTrack(entry, ImportTrackCandidate(title, "周杰伦")).score
            assertTrue("$title scored $score", score < IMPORT_SCORE_MEDIUM)
        }
        val same = scoreImportTrack(entry, ImportTrackCandidate("七里香 (完整版)", "周杰伦")).score
        assertTrue("完整版 scored $same", same >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `duration and album bonuses cannot lift a wrong version over the ceiling`() {
        val entry = PlaylistImportEntry("晴天", "周杰伦", album = "叶惠美", durationMs = 269_000L)
        val live = scoreImportTrack(entry, ImportTrackCandidate("晴天 (Live)", "周杰伦", "叶惠美", 269_000L))

        assertTrue(live.versionMismatch)
        assertEquals(IMPORT_VERSION_MISMATCH_CEILING, live.ceiling)
        assertTrue("score=${live.score}", live.score <= IMPORT_VERSION_MISMATCH_CEILING)
        assertTrue(IMPORT_VERSION_MISMATCH_CEILING < IMPORT_NETEASE_ACCEPT_SCORE)

        val studio = scoreImportTrack(entry, ImportTrackCandidate("晴天", "周杰伦", "叶惠美", 269_000L))
        assertEquals(false, studio.versionMismatch)
        assertEquals(100, studio.score)
    }

    @Test
    fun `an instrumental or cover video is not ticked for a plain request`() {
        val entry = PlaylistImportEntry("晴天", "周杰伦", durationMs = 270_000L)

        listOf("周杰伦 晴天 伴奏", "晴天 周杰伦 翻唱", "周杰伦 晴天 Live 演唱会").forEach { title ->
            val other = scoreImportBiliVideo(entry, video(title, "音乐搬运", durationSec = 270, play = 2_000_000L))
            assertTrue(title, other.versionMismatch)
            assertTrue("$title scored ${other.score}", other.score <= IMPORT_VERSION_MISMATCH_CEILING)
        }
        // 括号里的画质、修复说明不算另一个版本
        val official = scoreImportBiliVideo(entry, video("【4K修复版】周杰伦 晴天 官方MV", "杰威尔音乐", durationSec = 270))
        assertEquals(false, official.versionMismatch)
        assertTrue("official=${official.score}", official.score >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `a video without the requested version stays to confirm`() {
        val entry = PlaylistImportEntry("晴天 (Live)", "周杰伦", durationMs = 270_000L)

        val studio = scoreImportBiliVideo(entry, video("周杰伦 晴天 官方MV", "杰威尔音乐", durationSec = 270, play = 2_000_000L))
        assertTrue(studio.versionMismatch)
        assertTrue("studio=${studio.score}", studio.score <= IMPORT_VERSION_MISMATCH_CEILING)
        assertTrue("studio=${studio.score}", studio.score >= IMPORT_MIN_CANDIDATE_SCORE)

        val live = scoreImportBiliVideo(entry, video("周杰伦 晴天 Live 演唱会现场", "音乐现场", durationSec = 270, play = 2_000_000L))
        assertEquals(false, live.versionMismatch)
        assertTrue("live=${live.score}", live.score >= IMPORT_SCORE_HIGH)
    }

    @Test
    fun `dj in an artist's name is not a request for a dj version`() {
        val entry = PlaylistImportEntry("Lean On", "DJ Snake", durationMs = 180_000L)

        listOf("Lean On Official MV", "DJ Snake - Lean On (Official Video)").forEach { title ->
            val official = scoreImportBiliVideo(entry, video(title, "DJ Snake", durationSec = 180, play = 100_000L))
            assertEquals(title, false, official.versionMismatch)
            assertTrue("$title scored ${official.score}", official.score >= IMPORT_SCORE_HIGH)
        }
        // 真的是 DJ 版时照样拦下
        val remix = scoreImportBiliVideo(entry, video("DJ Snake - Lean On DJ版 Remix", "搬运", durationSec = 180))
        assertTrue(remix.versionMismatch)
        // 歌手后面括号里的说明仍然算数
        val live = PlaylistImportEntry("晴天", "周杰伦 (Live)", durationMs = 270_000L)
        assertTrue(scoreImportBiliVideo(live, video("周杰伦 晴天 官方MV", "杰威尔音乐", durationSec = 270)).versionMismatch)
    }

    @Test
    fun `a one character title matches when it stands alone and the artist agrees`() {
        val entry = PlaylistImportEntry("光", "陈粒")

        val official = scoreImportBiliVideo(entry, video("陈粒《光》官方MV", "陈粒"))
        assertTrue("official=${official.score}", official.score >= IMPORT_BILI_ACCEPT_SCORE)

        val inAnotherWord = scoreImportBiliVideo(entry, video("陈粒 时光机 现场", "陈粒"))
        assertTrue("inAnotherWord=${inAnotherWord.score}", inAnotherWord.score < IMPORT_BILI_ACCEPT_SCORE)
        val otherArtist = scoreImportBiliVideo(entry, video("《光》官方MV", "某乐队"))
        assertTrue("otherArtist=${otherArtist.score}", otherArtist.score < IMPORT_BILI_ACCEPT_SCORE)
    }

    @Test
    fun `a same titled video by someone else stays to confirm`() {
        val entry = PlaylistImportEntry("Hello", "Adele")
        val richie = video("Lionel Richie - Hello Official MV", "LionelRichieVEVO", durationSec = 240, play = 1_200_000L)

        val other = scoreImportBiliVideo(entry, richie)
        assertTrue(other.artistUnconfirmed)
        assertTrue("other=${other.score}", other.score <= IMPORT_UNCONFIRMED_ARTIST_CEILING)
        assertTrue("other=${other.score}", other.score >= IMPORT_BILI_ACCEPT_SCORE)
        assertTrue(IMPORT_UNCONFIRMED_ARTIST_CEILING < IMPORT_SCORE_MEDIUM)

        val adele = scoreImportBiliVideo(entry, video("Adele - Hello (Official Music Video)", "AdeleVEVO", durationSec = 240))
        assertEquals(false, adele.artistUnconfirmed)
        assertTrue("adele=${adele.score}", adele.score >= IMPORT_SCORE_HIGH)

        // 文本里本来就没写歌手时没什么可对的，不设这个上限
        val titleOnly = scoreImportBiliVideo(PlaylistImportEntry("Hello"), richie)
        assertEquals(false, titleOnly.artistUnconfirmed)
        assertTrue("titleOnly=${titleOnly.score}", titleOnly.score >= IMPORT_SCORE_MEDIUM)
    }
}
