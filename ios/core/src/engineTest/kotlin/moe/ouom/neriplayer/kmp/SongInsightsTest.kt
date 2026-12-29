package moe.ouom.neriplayer.kmp

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.data.model.insight.InsightRevision
import moe.ouom.neriplayer.kmp.insight.AudioAnalysis
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseSongFacts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.playback.ListeningSession

class SongInsightsTest {
    private var time = 1_800_000_000_000
    private var chorus = """{"code":200,"chorus":[{"id":1,"startTime":61230,"endTime":88410}]}"""
    private var facts = page("流行" to "songTag", "悲伤" to "songBizTag", "KTV" to "songBizTag")
    private val http = FakeHttp { if ("chorus" in it.url) chorus else facts }
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { time }
    private val listening = ListeningStore(context)
    private val insights = SongInsights(context, listening, NeteaseSongFacts(NeteaseTransport(http))) { _, _ -> listOf(TimedLyric(0, "眼泪 心碎 分手")) }

    private fun page(vararg tags: Pair<String, String>): String {
        val creatives = tags.joinToString(",") { (name, type) ->
            """{"creativeType":"$type","resources":[{"uiElement":{"mainTitle":{"title":"$name"}}}]}"""
        }
        return """{"code":200,"data":{"blocks":[{"code":"SONG_PLAY_ABOUT_SONG_BASIC","creatives":[$creatives,
            {"creativeType":"bpm","uiElement":{"textLinks":[{"text":"92"}]}}]}]}}"""
    }

    @Test
    fun platformAnswersAreMappedAndAskedOnlyOnce() = runTest {
        val found = assertNotNull(insights.lookUp(song("1"), 200_000))
        assertEquals("sad", found.moods.single().mood)
        assertEquals(listOf("流行", "KTV"), found.tags)
        assertEquals(92, found.bpm)
        assertEquals(61_230, found.chorus.single().startMs)
        assertFalse(found.isChorusTentative)
        assertTrue(found.usesPlatform && !found.usesAnalysis)
        assertEquals(-1, found.chorus.single().peakMs, "平台不说哪一刻最响")
        val asked = http.requests.size
        assertEquals(found, insights.lookUp(song("1"), 200_000))
        assertEquals(asked, http.requests.size)
    }

    /** 关掉的那一项不问也不显示，算过的留着，再打开马上就有 */
    @Test
    fun chorusAndMoodCanBeTurnedOffSeparately() = runTest {
        insights.showsMood = false
        val onlyChorus = assertNotNull(insights.lookUp(song("1"), 200_000))
        assertTrue(onlyChorus.moods.isEmpty() && onlyChorus.chorus.isNotEmpty())
        assertTrue(http.requests.all { "chorus" in it.url })
        insights.showsMood = true
        insights.showsChorus = false
        val onlyMood = assertNotNull(insights.lookUp(song("1"), 200_000))
        assertTrue(onlyMood.chorus.isEmpty() && onlyMood.moods.single().mood == "sad")
        insights.showsChorus = true
        val asked = http.requests.size
        assertEquals(61_230, insights.stored(song("1"), 200_000)?.chorus?.single()?.startMs)
        assertEquals(asked, http.requests.size)
        insights.showsMood = false
        insights.showsChorus = false
        assertFalse(insights.needsAnalysis(song("2"), 200_000))
    }

    @Test
    fun listsShowMoodAndGenrePerSong() = runTest {
        insights.lookUp(song("1"), 200_000)
        val lines = insights.lines(listOf(song("1"), song("2"), song("1")))
        assertEquals(setOf(song("1").key), lines.keys)
        assertEquals(listOf("sad"), lines.getValue(song("1").key).moods)
        assertEquals("流行", lines.getValue(song("1").key).tag)
        insights.showsMood = false
        assertTrue(insights.lines(listOf(song("1"))).isEmpty())
    }

    @Test
    fun emptyAnswersAreAskedAgainAfterTwoWeeks() = runTest {
        chorus = """{"code":200,"chorus":[]}"""
        facts = """{"code":200,"data":{"blocks":[]}}"""
        assertNull(insights.lookUp(song("1"), 200_000))
        val asked = http.requests.size
        time += 13 * DAY
        insights.lookUp(song("1"), 200_000)
        assertEquals(asked, http.requests.size)
        time += 2 * DAY
        facts = page("甜蜜" to "songBizTag")
        assertEquals("sweet", insights.lookUp(song("1"), 200_000)?.moods?.single()?.mood)
    }

    @Test
    fun aFailedRequestIsNotRememberedAsEmpty() = runTest {
        facts = """{"code":-462}"""
        assertFailsWith<NeriException> { insights.lookUp(song("1"), 200_000) }
        assertEquals(61_230, insights.stored(song("1"), 200_000)?.chorus?.single()?.startMs, "成功的那一半要留下")
        facts = page("治愈" to "songBizTag")
        assertEquals("healing", insights.lookUp(song("1"), 200_000)?.moods?.single()?.mood)
    }

    @Test
    fun analysisCoversSongsThePlatformDoesNotKnow() = runTest {
        val local = song("a", durationMs = 60_000, platform = Platform.LOCAL)
        assertTrue(insights.needsAnalysis(local, 60_000))
        assertNull(insights.lookUp(local, 60_000), "本地歌曲不向平台查询")
        val found = assertNotNull(insights.finish(local, 60_000, tune(seconds = 60), null))
        assertEquals(1f, found.moods.map { it.weight }.sum(), 0.01f)
        assertTrue(found.usesAnalysis && !found.usesPlatform)
        assertTrue(found.chorus.isNotEmpty())
        for (part in found.chorus) assertTrue(part.peakMs == -1L || part.peakMs in part.startMs..part.endMs, "$part")
        assertFalse(insights.needsAnalysis(local, 60_000))
        assertTrue(insights.needsAnalysis(local, 90_000), "换了另一版录音要重新分析")
        assertTrue(http.requests.isEmpty())
    }

    /** 换了新算法以后只重算情绪，算过的高潮留着；没开情绪时整首歌都不用重听 */
    @Test
    fun aNewVersionOnlyRenewsTheMood() = runTest {
        val local = song("a", durationMs = 60_000, platform = Platform.LOCAL)
        insights.finish(local, 60_000, tune(seconds = 60), null)
        context.database.use {
            execute("UPDATE track_insights SET revision = ?, chorus = '10000,20000,15000,900', moods = 'tense,1000', audio_ms = 60100", InsightRevision.LOCAL - 1)
        }
        insights.showsMood = false
        assertFalse(insights.needsAnalysis(local, 60_000))
        insights.showsMood = true
        assertTrue(insights.needsAnalysis(local, 60_000))
        val found = assertNotNull(insights.finish(local, 60_000, tune(seconds = 60), null))
        assertEquals(10_000, found.chorus.single().startMs)
        assertTrue(found.moods.none { it.mood == "tense" && it.weight == 1f }, "$found")
        assertFalse(insights.needsAnalysis(local, 60_000))
    }

    /** 旧高潮和解出来的声音对得上，和正在播放的时长却对不上：重新找一次，不然每次播放都会再听一遍 */
    @Test
    fun aChorusThatDoesNotFitThePlayingLengthIsFoundAgain() = runTest {
        val local = song("a", durationMs = 65_000, platform = Platform.LOCAL)
        insights.finish(local, 60_000, tune(seconds = 60), null)
        context.database.use { execute("UPDATE track_insights SET chorus = '10000,20000,15000,900', audio_ms = 55000") }
        assertTrue(insights.needsAnalysis(local, 65_000))
        insights.finish(local, 65_000, tune(seconds = 60), null)
        assertFalse(insights.needsAnalysis(local, 65_000))
    }

    @Test
    fun analysisOfAnotherRecordingIsThrownAway() = runTest {
        val local = song("a", durationMs = 60_000, platform = Platform.LOCAL)
        assertNull(insights.finish(local, 180_000, tune(seconds = 60), null))
        assertTrue(insights.needsAnalysis(local, 180_000))
    }

    @Test
    fun moodReportSplitsListeningTime() = runTest {
        facts = page("悲伤" to "songBizTag")
        insights.lookUp(song("1"), 200_000)
        facts = page("甜蜜" to "songBizTag", "流行" to "songTag")
        insights.lookUp(song("2"), 200_000)
        listening.record(song("1"), 90_000, ListeningSession())
        listening.record(song("2"), 30_000, ListeningSession())
        listening.record(song("3"), 60_000, ListeningSession())
        val report = insights.report(null)
        assertEquals(listOf("sad" to 90_000L, "sweet" to 30_000L), report.moods.map { it.mood to it.heardMs })
        assertEquals(0.75f, report.moods.first().share)
        assertEquals("1", report.moods.first().songs.single().song.id)
        assertEquals("流行", report.tags.single().tag)
        assertEquals(2 to 3, report.analyzedSongs to report.totalSongs)
    }

    /** 每拍一次的和弦，音高逐段变化，足够让分析器给出结论 */
    private fun tune(seconds: Int): AudioAnalysis {
        val rate = 22_050
        val analysis = AudioAnalysis(rate)
        val notes = listOf(220.0, 261.6, 329.6, 293.7)
        val sample = { index: Int ->
            val at = index.toDouble() / rate
            val beat = at % 0.5
            val note = notes[(at / 2).toInt() % notes.size]
            val level = 0.4 * kotlin.math.exp(-beat * 5) * if (at.toInt() / 15 % 2 == 0) 0.6 else 1.0
            (level * (sin(2 * PI * note * at) + 0.5 * sin(4 * PI * note * at) + 0.3 * sin(6 * PI * note * at))).toFloat()
        }
        analysis.push(seconds * rate, sample, sample)
        return analysis
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
