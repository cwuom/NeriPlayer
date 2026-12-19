package moe.ouom.neriplayer.platform.netease.insight

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NeteaseTrackInsightSourceTest {
    private fun source(chorus: String = "{}", summary: String = "{}", detail: String = "{}") =
        NeteaseTrackInsightSource({ chorus }, { summary }, { detail })

    @Test
    fun labelledChorusIsParsed() = runTest {
        val found = source(
            chorus = """{"code":200,"chorus":[{"id":7,"startTime":52300,"endTime":81250,"ugcLocked":false}],"data":[]}"""
        ).chorus(7)
        assertEquals(52_300L, found?.main?.startMs)
        assertEquals(81_250L, found?.main?.endMs)
        assertNull(found?.main?.peakMs)
    }

    @Test
    fun unlistedSongIsNotAFailure() = runTest {
        assertNull(source(chorus = """{"code":200,"chorus":[],"data":[]}""").chorus(1))
        assertNull(parseNeteaseChorus("""{"code":200,"chorus":[{"id":7,"startTime":9,"endTime":9}]}""", 7))
    }

    /** 失败和没有收录必须分开，否则一次网络抖动会被记成“平台没有这首歌”。 */
    @Test
    fun businessFailureIsThrown() {
        assertThrows(IOException::class.java) { parseNeteaseChorus("""{"code":-460,"message":"cheating"}""", 7) }
    }

    @Test
    fun scenesStayTagsAndMoodsKeepTheirOrder() {
        val tags = listOf("悲伤", "KTV", "思念", "助眠", "伤感")
        val moods = NeteaseMoodTags.moodsOf(tags)
        assertEquals(listOf(MusicMood.Sad, MusicMood.Longing), moods.map { it.mood })
        assertTrue(moods[0].weight > moods[1].weight)
        assertEquals(1f, moods.sumOf { it.weight.toDouble() }.toFloat(), 1e-4f)
        assertEquals(listOf("KTV", "助眠"), NeteaseMoodTags.nonMoodTags(tags))
    }

    @Test
    fun aliasesCoverEveryMoodWithoutCountingSynonymsOrScenesTwice() {
        val aliases = listOf(
            "开心", "动感十足", "亢奋", "激昂", "自信满满", "甜美", "温馨浪漫", "暖心", "轻松", "宁静",
            "空灵", "想念", "孤单", "悲情", "心碎", "忧郁", "焦虑"
        )
        val scenes = listOf("伤感情歌", "安静读书", "轻音乐", "KTV", "助眠", "未知标签")
        val tags = aliases + listOf(" 寂寞 ", "心碎", "憂鬱") + scenes
        assertEquals(MusicMood.entries, NeteaseMoodTags.moodsOf(tags).map { it.mood })
        assertEquals(NeteaseMoodTags.moodsOf(aliases), NeteaseMoodTags.moodsOf(tags))
        assertEquals(scenes, NeteaseMoodTags.nonMoodTags(tags))
        assertEquals(listOf(MusicMood.Melancholy), NeteaseMoodTags.moodsOf(listOf(" 憂鬱 ")).map { it.mood })
    }

    @Test
    fun matchedTrackIsOnlyUsedWhenTheRecordingLengthAgrees() = runTest {
        val detail = """{"code":200,"songs":[{"id":99,"name":"a","duration":200000}]}"""
        val song = foreign(durationMs = 200_900L)
        assertEquals(99L, source(detail = detail).resolveSongId(song))
        assertNull(source(detail = detail).resolveSongId(song.copy(durationMs = 214_000L)))
        assertNull(source(detail = detail).resolveSongId(song.copy(matchedLyricSource = MusicPlatform.QQ_MUSIC)))
    }

    /** 核对版本时被风控，曾被当成“版本不符”而记成平台没有这首歌。 */
    @Test
    fun refusedVersionCheckIsAFailureNotAMismatch() = runTest {
        val song = foreign(durationMs = 200_000L)
        val failure = runCatching { source(detail = """{"code":-460,"message":"cheating"}""").resolveSongId(song) }.exceptionOrNull()
        assertTrue("$failure", failure is IOException)
        assertNull("确实没有这首歌", source(detail = """{"code":200,"songs":[]}""").resolveSongId(song))
    }

    @Test
    fun subjectFollowsTheMatchWithoutAskingThePlatform() {
        val matched = foreign(durationMs = 200_000L)
        assertEquals(99L, NeteaseTrackInsightSource.subjectOf(matched))
        assertNull(NeteaseTrackInsightSource.subjectOf(matched.copy(matchedSongId = null)))
        assertNull(NeteaseTrackInsightSource.subjectOf(matched.copy(matchedLyricSource = MusicPlatform.QQ_MUSIC)))
        assertEquals(5L, NeteaseTrackInsightSource.subjectOf(matched.copy(album = "Netease", channelId = "netease", audioId = "5")))
    }

    private fun foreign(durationMs: Long) = SongItem(
        id = 5L, name = "a", artist = "b", album = "Bilibili", albumId = 0L, durationMs = durationMs, coverUrl = null,
        matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = "99"
    )
}
