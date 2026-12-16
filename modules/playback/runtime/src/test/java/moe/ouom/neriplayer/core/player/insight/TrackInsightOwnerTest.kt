package moe.ouom.neriplayer.core.player.insight

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatureExtractor
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.stats.insight.InsightAnswer
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrackInsightOwnerTest {
    private val song = SongItem(
        id = 1L, name = "a", artist = "b", album = "Netease", albumId = 1L, durationMs = 60_000L, coverUrl = null
    )
    private val chorus = TrackChorus(ChorusSpan(20_000, 40_000), source = InsightSource.Netease)
    private val mood = TrackMood(listOf(MoodShare(MusicMood.Sad, 1f)), source = InsightSource.Netease)
    private val both = TrackInsightPreferences(InsightParts(chorus = true, mood = true), InsightSource.Netease)
    private val onlyChorus = both.copy(parts = InsightParts(chorus = true, mood = false))
    private val onlyMood = both.copy(parts = InsightParts(chorus = false, mood = true))

    private class FakePort(private val clock: () -> Long) : TrackInsightPort {
        val saved = HashMap<Pair<String, InsightSource>, TrackInsightRecord>()
        var chorusAnswer: () -> TrackChorus? = { null }
        var moodAnswer: () -> TrackMood? = { null }
        var subject: String? = "1"
        var cached = true
        var defer = false
        var decodedSeconds = 60
        var playingMs: Long? = 60_000L
        var codecAvailable = true
        var powerSavingStartsDuringDecode = false
        val asked = ArrayList<String>()
        var decodeCalls = 0
        val lyricRequests = ArrayList<Boolean>()
        override val isPlaying = MutableStateFlow(true)

        override suspend fun find(identityKey: String, source: InsightSource) = saved[identityKey to source]
        override suspend fun save(identityKey: String, record: TrackInsightRecord) {
            saved[identityKey to record.source] = record
        }
        override suspend fun forget(identityKey: String, source: InsightSource) { saved.remove(identityKey to source) }
        override fun platformSubject(song: SongItem) = subject
        override suspend fun resolvePlatformSong(song: SongItem) = subject?.toLong()
        override suspend fun platformChorus(songId: Long): TrackChorus? { asked += "chorus"; return chorusAnswer() }
        override suspend fun platformMood(songId: Long): TrackMood? { asked += "mood"; return moodAnswer() }
        override fun playingDurationMs() = playingMs
        override suspend fun currentAudio(song: SongItem): TrackAudio? = if (cached) TrackAudio.Local("file:///a") else null
        override suspend fun decode(audio: TrackAudio): TrackFeatures? {
            decodeCalls++
            if (powerSavingStartsDuringDecode) { powerSavingStartsDuringDecode = false; defer = true; return null }
            if (!codecAvailable) return null
            val extractor = TrackFeatureExtractor(RATE)
            repeat(RATE * decodedSeconds) { index ->
                val value = kotlin.math.sin(index * 0.12f) * 0.4f
                extractor.push(value, value)
            }
            return extractor.finish()
        }
        override suspend fun lyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric> {
            lyricRequests += allowNetwork
            throw IOException("no lyrics")
        }
        override fun shouldDeferAnalysis() = defer
        override fun nowMs() = clock()

        private companion object { const val RATE = 11_025 }
    }

    private fun TestScope.owner(port: FakePort) = TrackInsightOwner(port, StandardTestDispatcher(testScheduler))
    private fun TestScope.port() = FakePort { testScheduler.currentTime }
    private fun FakePort.record(source: InsightSource) = saved[song.stableKey() to source]
    private fun FakePort.answerAll() { chorusAnswer = { chorus }; moodAnswer = { mood } }

    @Test
    fun platformResultIsStoredAndLocalAnalysisIsSkipped() = runTest {
        val port = port().apply { answerAll() }
        owner(port).ensure(song, both)
        assertEquals(chorus, port.record(InsightSource.Netease)?.chorus?.value)
        assertEquals(60_000L, port.record(InsightSource.Netease)?.audioMs)
        assertEquals(0, port.decodeCalls)
    }

    @Test
    fun songMissingFromThePlatformFallsBackToLocalAnalysis() = runTest {
        val port = port()
        owner(port).ensure(song, both)
        assertNotNull(port.record(InsightSource.Local)?.mood?.value)
        assertEquals(InsightAnswer<TrackChorus>(null), port.record(InsightSource.Netease)?.chorus)
    }

    /** 平台只有曲风没有情绪时，也要在本地补上情绪，但不重算已经有的高潮。 */
    @Test
    fun onlyTheMissingHalfIsAnalysed() = runTest {
        val port = port().apply { answerAll(); moodAnswer = { mood.copy(moods = emptyList(), tags = listOf("流行")) } }
        owner(port).ensure(song, both)
        assertEquals(1, port.decodeCalls)
        assertNull("平台已有高潮", port.record(InsightSource.Local)?.chorus)
        assertNotNull(port.record(InsightSource.Local)?.mood)
    }

    @Test
    fun disabledPartIsNeitherRequestedNorComputed() = runTest {
        val port = port()
        val owner = owner(port)
        owner.ensure(song, onlyMood)
        assertEquals(listOf("mood"), port.asked)
        assertNull(port.record(InsightSource.Netease)?.chorus)
        assertNull(port.record(InsightSource.Local)?.chorus)
        // 重新打开后只补之前没问的那一项
        owner.ensure(song, both)
        assertEquals(listOf("mood", "chorus"), port.asked)
        assertNotNull(port.record(InsightSource.Local)?.chorus)
        assertNotNull(port.record(InsightSource.Local)?.mood?.value)
    }

    @Test
    fun oneFailedRequestDoesNotDiscardTheOther() = runTest {
        val port = port().apply { answerAll(); chorusAnswer = { throw IOException("offline") } }
        val owner = owner(port)
        owner.ensure(song, both)
        assertEquals(mood, port.record(InsightSource.Netease)?.mood?.value)
        assertNull("没问到不能记成没有", port.record(InsightSource.Netease)?.chorus)
        port.answerAll()
        owner.ensure(song, both)
        assertEquals("只重试失败的那项", listOf("chorus", "mood", "chorus"), port.asked)
        assertEquals(chorus, port.record(InsightSource.Netease)?.chorus?.value)
    }

    @Test
    fun totalFailureLeavesNoPlatformRecord() = runTest {
        val port = port().apply { chorusAnswer = { throw IOException() }; moodAnswer = { throw IOException() } }
        owner(port).ensure(song, both)
        assertNull(port.record(InsightSource.Netease))
        assertNotNull(port.record(InsightSource.Local))
    }

    @Test
    fun localSourceNeverTouchesTheNetwork() = runTest {
        val port = port()
        owner(port).ensure(song, both.copy(source = InsightSource.Local))
        assertEquals(emptyList<String>(), port.asked)
        assertEquals("歌词也只能读本机已有的", listOf(false), port.lyricRequests)
        assertEquals(1, port.decodeCalls)
    }

    @Test
    fun storedResultsAreReused() = runTest {
        val port = port()
        val owner = owner(port)
        owner.ensure(song, both)
        owner.ensure(song, both)
        assertEquals(1, port.decodeCalls)
    }

    @Test
    fun emptyPlatformAnswerIsAskedAgainOnlyAfterItExpires() = runTest {
        val port = port()
        val owner = owner(port)
        owner.ensure(song, onlyChorus)
        owner.ensure(song, onlyChorus)
        assertEquals(1, port.asked.size)
        advanceTimeBy(PlatformInsightLookup.EMPTY_ANSWER_TTL_MS + 1)
        owner.ensure(song, onlyChorus)
        assertEquals(2, port.asked.size)
    }

    @Test
    fun changingTheMatchReplacesTheOldAnswer() = runTest {
        val port = port().apply { answerAll() }
        val current = MutableStateFlow<SongItem?>(song)
        owner(port).observe(backgroundScope, current, MutableStateFlow(both))
        advanceTimeBy(5_000)
        assertEquals("1", port.record(InsightSource.Netease)?.subject)
        port.subject = "9"
        current.value = song.copy(matchedSongId = "9")
        advanceTimeBy(5_000)
        assertEquals("9", port.record(InsightSource.Netease)?.subject)
        port.subject = null
        current.value = song.copy(matchedSongId = null, name = "cleared")
        advanceTimeBy(5_000)
        assertNull(port.record(InsightSource.Netease))
    }

    /** 换了音源时平台给的是另一版录音的时间点，要按实际播放的音频另算。 */
    @Test
    fun replacedRecordingGetsItsOwnChorus() = runTest {
        val port = port().apply { answerAll(); playingMs = 72_000L; decodedSeconds = 72 }
        owner(port).ensure(song, both)
        assertEquals(1, port.decodeCalls)
        assertNotNull(port.record(InsightSource.Local)?.chorus)
        assertNull("情绪与版本无关，沿用平台的", port.record(InsightSource.Local)?.mood)
    }

    @Test
    fun analysisWaitsForTheCacheAndForPowerSaving() = runTest {
        val port = port().apply { cached = false; defer = true }
        owner(port).observe(backgroundScope, MutableStateFlow(song), MutableStateFlow(both))
        advanceTimeBy(60_000)
        assertEquals(0, port.decodeCalls)
        port.cached = true
        advanceTimeBy(60_000)
        assertEquals("省电时不应分析", 0, port.decodeCalls)
        port.defer = false
        advanceTimeBy(10_000)
        assertEquals(1, port.decodeCalls)
    }

    @Test
    fun powerSavingDuringDecodingPausesAndThenStartsOver() = runTest {
        val port = port().apply { powerSavingStartsDuringDecode = true }
        owner(port).observe(backgroundScope, MutableStateFlow(song), MutableStateFlow(both))
        advanceTimeBy(60_000)
        assertEquals(1, port.decodeCalls)
        port.defer = false
        advanceTimeBy(10_000)
        assertEquals(2, port.decodeCalls)
        assertNotNull(port.record(InsightSource.Local))
    }

    @Test
    fun skippingThroughSongsCausesNoWork() = runTest {
        val port = port()
        val current = MutableStateFlow<SongItem?>(song)
        owner(port).observe(backgroundScope, current, MutableStateFlow(both))
        repeat(6) {
            current.value = song.copy(id = it % 2L)
            advanceTimeBy(1_000)
        }
        assertEquals(0, port.asked.size + port.decodeCalls)
    }

    /** 打开应用会恢复上次的歌，加载失败时当前歌曲也有值，这些都不算在听。 */
    @Test
    fun nothingHappensUntilTheSongIsActuallyPlaying() = runTest {
        val port = port().apply { isPlaying.value = false }
        owner(port).observe(backgroundScope, MutableStateFlow(song), MutableStateFlow(both))
        advanceTimeBy(60_000)
        port.isPlaying.value = true
        advanceTimeBy(1_000)
        port.isPlaying.value = false
        advanceTimeBy(60_000)
        assertEquals(0, port.asked.size + port.decodeCalls)
        port.isPlaying.value = true
        advanceTimeBy(3_000)
        assertEquals(2, port.asked.size)
    }

    @Test
    fun disablingBothFeaturesStopsEverything() = runTest {
        val port = port()
        val nothing = both.copy(parts = InsightParts(chorus = false, mood = false))
        owner(port).observe(backgroundScope, MutableStateFlow(song), MutableStateFlow(nothing))
        advanceTimeBy(30_000)
        assertEquals(0, port.asked.size + port.decodeCalls)
    }

    /** 缓存了别的录音时，时间点对不上，宁可不要结果。 */
    @Test
    fun audioOfADifferentLengthIsRejected() = runTest {
        val port = port().apply { decodedSeconds = 30 }
        val owner = owner(port)
        owner.ensure(song, both)
        owner.ensure(song, both)
        assertNull(port.record(InsightSource.Local))
        assertEquals("同一进程内不应反复解码", 1, port.decodeCalls)
    }

    @Test
    fun longRecordingsAreNotDecoded() = runTest {
        val port = port().apply { playingMs = 3_600_000L }
        owner(port).ensure(song.copy(durationMs = 3_600_000L), both)
        assertEquals(0, port.decodeCalls)
    }

    /** 解码器被系统收走与歌曲无关，曾被当成“读不了”而整个进程内不再尝试。 */
    @Test
    fun reclaimedCodecIsTriedAgainNextTime() = runTest {
        val port = port().apply { codecAvailable = false }
        val owner = owner(port)
        owner.ensure(song, both)
        assertNull(port.record(InsightSource.Local))
        port.codecAvailable = true
        owner.ensure(song, both)
        assertNotNull(port.record(InsightSource.Local))
    }
}
