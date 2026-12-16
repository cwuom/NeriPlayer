package moe.ouom.neriplayer.data.stats.insight

import moe.ouom.neriplayer.data.local.database.dao.TrackMoodListeningRow
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackInsightCodecTest {
    @Test
    fun chorusSurvivesARoundTrip() {
        val chorus = TrackChorus(
            ChorusSpan(53_470, 72_100, 56_300, 0.9f),
            listOf(ChorusSpan(113_000, 139_000)),
            InsightSource.Local
        )
        assertEquals(chorus, TrackInsightCodec.decodeChorus(TrackInsightCodec.encodeChorus(chorus), InsightSource.Local))
        assertNull(TrackInsightCodec.decodeChorus(TrackInsightCodec.encodeChorus(null), InsightSource.Local))
    }

    @Test
    fun damagedRecordsAreSkippedOneByOne() {
        val chorus = TrackInsightCodec.decodeChorus("abc;9,5,-1,1000;1000,2000,-1,1000", InsightSource.Netease)
        assertEquals(1_000L, chorus?.main?.startMs)
        assertNull(chorus?.main?.peakMs)
        assertNull(TrackInsightCodec.decodeChorus("garbage", InsightSource.Local))
    }

    @Test
    fun unknownMoodIsDroppedAndTheRestStillSumsToOne() {
        val moods = TrackInsightCodec.decodeMoods("sad,300;future_mood,400;calm,100;happy,-5")
        assertEquals(listOf(MusicMood.Sad, MusicMood.Calm), moods.map(MoodShare::mood))
        assertEquals(0.75f, moods.first().weight, 1e-4f)
    }

    @Test
    fun tagsWithSeparatorsDoNotSplit() {
        assertEquals(listOf("流行 摇滚", "KTV"), TrackInsightCodec.decodeTags(TrackInsightCodec.encodeTags(listOf("流行\n摇滚", "KTV", " ", "KTV"))))
    }

    @Test
    fun listeningTimeIsSplitAcrossMoodsWithoutDoubleCounting() {
        val rows = listOf(
            row("a", "netease", "sad,750;calm,250", "流行", 4_000),
            row("a", "local", "happy,1000", "", 4_000),
            row("b", "local", "sad,1000", "", 1_000),
            row("c", "netease", "", "流行", 5_000)
        )
        val result = summarizeMoodListening(rows, InsightSource.Netease, totalTracks = 6, trackLimit = 5)
        assertEquals(listOf(MusicMood.Sad, MusicMood.Calm), result.moods.map(MoodListening::mood))
        assertEquals(4_000L, result.moods.first().listenMs)
        assertEquals(1f, result.moods.sumOf { it.share.toDouble() }.toFloat(), 1e-4f)
        assertEquals(
            "每首歌给出的是时段内的完整收听时长",
            listOf(MoodTrackListening("a", 4_000), MoodTrackListening("b", 1_000)), result.moods.first().tracks
        )
        assertEquals(2, result.analyzedTracks)
        assertEquals(6, result.totalTracks)
        assertEquals(TagListening("流行", 9_000, 2), result.tags.single())
    }

    @Test
    fun preferredSourceDecidesWhichMoodsCount() {
        val rows = listOf(row("a", "netease", "sad,1000", "", 10), row("a", "local", "happy,1000", "", 10))
        fun first(source: InsightSource) = summarizeMoodListening(rows, source, 1, 5).moods.single().mood
        assertEquals(MusicMood.Sad, first(InsightSource.Netease))
        assertEquals(MusicMood.Happy, first(InsightSource.Local))
        assertTrue(summarizeMoodListening(emptyList(), InsightSource.Local, 0, 5).moods.isEmpty())
    }

    private fun row(key: String, source: String, moods: String, tags: String, listenMs: Long) =
        TrackMoodListeningRow(identityKey = key, source = source, moods = moods, tags = tags, listenMs = listenMs)
}
