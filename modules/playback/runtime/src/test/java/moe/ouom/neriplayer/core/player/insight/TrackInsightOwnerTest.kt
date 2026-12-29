package moe.ouom.neriplayer.core.player.insight

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
import moe.ouom.neriplayer.data.model.insight.InsightRevision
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
import org.junit.Assert.assertTrue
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
        var onDecoded: () -> Unit = {}
        var steadyTone = false
        override val recordingMs = MutableStateFlow(60_000L)
        var playingMs: Long by recordingMs::value
        var codecAvailable = true
        var powerSavingStartsDuringDecode = false
        var powerSavingStartsAfterChecks: Int? = null
        var audio = "file:///a"
        var unreadable: String? = null
        val asked = ArrayList<String>()
        val overwrites = ArrayList<Boolean>()
        var resolves: (SongItem) -> Boolean = { true }
        var resolveCalls = 0
        var decodeCalls = 0
        val lyricRequests = ArrayList<Boolean>()
        override val isPlaying = MutableStateFlow(true)

        override suspend fun find(identityKey: String, source: InsightSource) = saved[identityKey to source]
        override suspend fun save(identityKey: String, record: TrackInsightRecord, overwrite: Boolean) {
            saved[identityKey to record.source] = record.completedBy(saved[identityKey to record.source])
            overwrites += overwrite
        }
        override suspend fun rematch(identityKey: String, subject: String?) {
            saved[identityKey to InsightSource.Netease] = TrackInsightRecord(InsightSource.Netease, null, null, subject, revision = 2, updatedAt = nowMs())
        }
        override fun platformSubject(song: SongItem) = subject
        var answerDelayMs = 0L
        override suspend fun resolvePlatformSong(song: SongItem): Long? {
            delay(answerDelayMs)
            resolveCalls++
            return subject?.toLong()?.takeIf { resolves(song) }
        }
        override suspend fun platformChorus(songId: Long): TrackChorus? { asked += "chorus"; return chorusAnswer() }
        override suspend fun platformMood(songId: Long): TrackMood? { asked += "mood"; return moodAnswer() }
        override fun playingDurationMs() = playingMs.takeIf { it > 0L }
        override suspend fun currentAudio(song: SongItem): TrackAudio? = if (cached) TrackAudio.Local(audio) else null
        override suspend fun decode(audio: TrackAudio): TrackFeatures? {
            decodeCalls++
            if (audio.identity == unreadable) throw IOException("unsupported")
            if (powerSavingStartsDuringDecode) { powerSavingStartsDuringDecode = false; defer = true; return null }
            if (!codecAvailable) return null
            val extractor = TrackFeatureExtractor(RATE)
            val block = RATE / 5
            repeat(decodedSeconds * 5) { part ->
                val step = if (steadyTone || part / 5 % 2 == 0) 0.12f else 0.18f
                val tone = FloatArray(block) { kotlin.math.sin((part * block + it) * step) * 0.4f }
                extractor.push(tone, FloatArray(block), block)
            }
            return extractor.finish().also { onDecoded() }
        }
        override suspend fun lyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric> {
            lyricRequests += allowNetwork
            throw IOException("no lyrics")
        }
        override fun shouldDeferAnalysis(): Boolean {
            powerSavingStartsAfterChecks?.let { left ->
                powerSavingStartsAfterChecks = (left - 1).takeIf { it > 0 }
                if (left == 1) defer = true
            }
            return defer
        }
        override fun nowMs() = clock()

        private companion object { const val RATE = 11_025 }
    }

    private fun TestScope.owner(port: FakePort) = TrackInsightOwner(port, StandardTestDispatcher(testScheduler))
    private fun TestScope.port() = FakePort { testScheduler.currentTime }
    private fun FakePort.record(source: InsightSource) = saved[song.stableKey() to source]
    private fun FakePort.answerAll() { chorusAnswer = { chorus }; moodAnswer = { mood } }

    @Test
    fun legacyMoodIsRecomputedOnceWhileChorusOnlyRequestsAvoidDecoding() = runTest {
        val port = port().apply { steadyTone = true }
        val key = song.stableKey() to InsightSource.Local
        val previous = TrackInsightRecord(
            source = InsightSource.Local,
            chorus = InsightAnswer(chorus.copy(source = InsightSource.Local)),
            mood = InsightAnswer(mood.copy(source = InsightSource.Local)),
            audioMs = 60_000,
            revision = 3,
            updatedAt = 0
        )
        port.saved[key] = previous
        val owner = owner(port)
        owner.ensure(song, onlyChorus)
        assertEquals(0, port.decodeCalls)
        repeat(2) { owner.ensure(song, onlyMood) }
        val latest = port.saved.getValue(key)
        assertEquals(1, port.decodeCalls)
        assertEquals(InsightRevision.LOCAL, latest.revision)
        assertEquals(previous.chorus, latest.chorus)
        assertNull(requireNotNull(latest.mood).value)
    }

    @Test
    fun backgroundRefreshRetriesAnEmptyV4MoodOnceAndKeepsTheNegativeChorusAnswer() = runTest {
        val port = port()
        val key = song.stableKey() to InsightSource.Local
        port.saved[key] = TrackInsightRecord(
            InsightSource.Local, InsightAnswer(null), InsightAnswer(null), audioMs = 60_000, revision = 4, updatedAt = 0
        )
        val background = LocalInsightAnalysis(port, StandardTestDispatcher(testScheduler), background = true)
        repeat(2) {
            background.refresh(key.first, song, both.parts, allowNetworkLyrics = false) { TrackAudio.Local(port.audio) }
        }
        val refreshed = port.saved.getValue(key)
        assertEquals(1, port.decodeCalls)
        assertEquals(listOf(false), port.lyricRequests)
        assertEquals(InsightRevision.LOCAL, refreshed.revision)
        assertEquals(InsightAnswer<TrackChorus>(null), refreshed.chorus)
        assertNotNull(refreshed.mood?.value)
    }

    @Test
    fun playingDurationCannotBridgeIncompatibleRecordingsWhileRefreshingMood() = runTest {
        val port = port().apply {
            playingMs = 65_000L
            decodedSeconds = 70
        }
        val key = song.stableKey() to InsightSource.Local
        val original = TrackInsightRecord(
            InsightSource.Local, InsightAnswer(chorus.copy(source = InsightSource.Local)),
            InsightAnswer(mood.copy(source = InsightSource.Local)), audioMs = 60_000, revision = 3, updatedAt = 0
        )
        port.saved[key] = original
        val background = LocalInsightAnalysis(port, StandardTestDispatcher(testScheduler), background = true)
        background.refresh(key.first, song, both.parts, allowNetworkLyrics = false) { TrackAudio.Local(port.audio) }
        assertEquals(original, port.saved[key])
        assertTrue(port.lyricRequests.isEmpty())

        val owner = owner(port)
        repeat(2) { owner.ensure(song, both) }
        val refreshed = port.saved.getValue(key)
        assertEquals(LocalInsightAnalysis.REVISION, refreshed.revision)
        assertEquals(70f, requireNotNull(refreshed.audioMs) / 1_000f, 1f)
        assertNotNull(refreshed.chorus)
        assertNotNull(refreshed.mood)
        assertEquals(2, port.decodeCalls)
    }

    @Test
    fun aConcurrentRefreshDuringDecodingMakesAnalysisAndSavingUnnecessary() = runTest {
        val port = port()
        val key = song.stableKey() to InsightSource.Local
        val current = TrackInsightRecord(
            InsightSource.Local, InsightAnswer(null), InsightAnswer(null),
            audioMs = 60_000, revision = LocalInsightAnalysis.REVISION, updatedAt = 1
        )
        port.onDecoded = { port.saved[key] = current }
        owner(port).ensure(song, both.copy(source = InsightSource.Local))
        assertTrue(port.lyricRequests.isEmpty())
        assertTrue(port.overwrites.isEmpty())
        assertEquals(current, port.saved[key])
    }

    @Test
    fun aNewerLocalAnalysisIsNeverDowngradedToFillOnePart() = runTest {
        val port = port()
        val key = song.stableKey() to InsightSource.Local
        val future = TrackInsightRecord(
            InsightSource.Local, null, null, audioMs = 60_000, revision = LocalInsightAnalysis.REVISION + 1, updatedAt = 0
        )
        port.saved[key] = future
        owner(port).ensure(song, both)
        assertEquals(0, port.decodeCalls)
        assertEquals(future, port.saved[key])
    }

    @Test
    fun aSteadyToneIsRememberedAsInconclusiveWithoutRepeatedDecoding() = runTest {
        val port = port().apply { steadyTone = true }
        val owner = owner(port)
        repeat(2) { owner.ensure(song, onlyMood) }
        val answer = requireNotNull(port.record(InsightSource.Local)?.mood)
        assertNull(answer.value)
        assertEquals(1, port.decodeCalls)
    }

    /** 平台标注并不总是准，有结果时也要在本地算一份来补充。 */
    @Test
    fun localAnalysisRunsAlongsideThePlatform() = runTest {
        val port = port().apply { answerAll() }
        owner(port).ensure(song, both)
        assertEquals(chorus, port.record(InsightSource.Netease)?.chorus?.value)
        assertEquals(60_000L, port.record(InsightSource.Netease)?.audioMs)
        assertEquals(1, port.decodeCalls)
        assertNotNull(port.record(InsightSource.Local)?.mood?.value)
    }

    /** 平台迟迟不答时，本机已有的音频不必等它。 */
    @Test
    fun slowPlatformDoesNotHoldBackLocalAnalysis() = runTest {
        val port = port().apply { answerDelayMs = 30_000L }
        owner(port).observe(backgroundScope, MutableStateFlow(song), MutableStateFlow(both))
        advanceTimeBy(5_000)
        assertNotNull(port.record(InsightSource.Local))
        assertNull(port.record(InsightSource.Netease))
    }

    @Test
    fun songMissingFromThePlatformFallsBackToLocalAnalysis() = runTest {
        val port = port()
        owner(port).ensure(song, both)
        assertNotNull(port.record(InsightSource.Local)?.mood?.value)
        assertEquals(InsightAnswer<TrackChorus>(null), port.record(InsightSource.Netease)?.chorus)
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
    fun storedPlatformAliasesRefreshOnlyTheMoodOnceAndKeepTheChorus() = runTest {
        val port = port()
        val key = song.stableKey() to InsightSource.Netease
        val original = TrackInsightRecord(
            InsightSource.Netease, InsightAnswer(chorus), InsightAnswer(mood.copy(tags = listOf("流行", "心碎"))),
            subject = "1", audioMs = 60_000, revision = 1, updatedAt = 0
        )
        port.saved[key] = original
        val lookup = PlatformInsightLookup(port)
        lookup.refresh(key.first, song, onlyChorus.parts)
        assertTrue(port.asked.isEmpty())
        port.moodAnswer = { throw IOException("offline") }
        lookup.refresh(key.first, song, both.parts)
        assertEquals(original, port.saved[key])
        val updated = mood.copy(moods = listOf(MoodShare(MusicMood.Heartbroken, 1f)), tags = listOf("流行"))
        port.moodAnswer = { updated }
        repeat(2) { lookup.refresh(key.first, song, both.parts) }
        assertEquals(listOf("mood", "mood"), port.asked)
        val latest = port.saved.getValue(key)
        assertEquals(2, latest.revision)
        assertEquals(original.chorus, latest.chorus)
        assertEquals(updated, latest.mood?.value)
    }

    @Test
    fun unchangedPlatformTagsAndNewerAnswersDoNotNeedRefresh() = runTest {
        val port = port()
        val key = song.stableKey() to InsightSource.Netease
        val lookup = PlatformInsightLookup(port)
        val original = TrackInsightRecord(
            InsightSource.Netease, InsightAnswer(chorus), InsightAnswer(mood.copy(tags = listOf("民谣", "助眠"))),
            subject = "1", audioMs = 60_000, revision = 1, updatedAt = 0
        )
        port.saved[key] = original
        lookup.refresh(key.first, song, both.parts)
        port.saved[key] = original.copy(mood = null, revision = PlatformInsightLookup.REVISION + 1)
        lookup.refresh(key.first, song, both.parts)
        assertEquals(0, port.resolveCalls)
    }

    @Test
    fun aChorusOnlyWriteDoesNotMarkOldPlatformTagsAsRefreshed() = runTest {
        val port = port().apply { answerAll() }
        val key = song.stableKey() to InsightSource.Netease
        val lookup = PlatformInsightLookup(port)
        port.saved[key] = TrackInsightRecord(
            InsightSource.Netease, null, InsightAnswer(mood.copy(tags = listOf("亢奋"))),
            subject = "1", audioMs = 60_000, revision = 1, updatedAt = 0
        )
        lookup.refresh(key.first, song, onlyChorus.parts)
        assertEquals(1, port.saved.getValue(key).revision)
        lookup.refresh(key.first, song, onlyMood.parts)
        assertEquals(listOf("chorus", "mood"), port.asked)
        assertEquals(2, port.saved.getValue(key).revision)
    }

    @Test
    fun refreshingLegacyMoodLeavesAnExpiredChorusDueAfterAFailedRequest() = runTest {
        val port = port()
        val key = song.stableKey() to InsightSource.Netease
        port.saved[key] = TrackInsightRecord(
            InsightSource.Netease, InsightAnswer(null), InsightAnswer(mood.copy(tags = listOf("心碎"))),
            subject = "1", audioMs = 60_000, revision = 1, updatedAt = 0
        )
        val lookup = PlatformInsightLookup(port)
        advanceTimeBy(PlatformInsightLookup.EMPTY_ANSWER_TTL_MS + 1)
        port.chorusAnswer = { throw IOException("offline") }
        port.moodAnswer = { mood }
        lookup.refresh(key.first, song, both.parts)
        assertEquals(2, port.saved.getValue(key).revision)
        port.answerAll()
        repeat(2) { lookup.refresh(key.first, song, both.parts) }
        assertEquals(listOf("chorus", "mood", "chorus"), port.asked)
        assertEquals(chorus, port.saved.getValue(key).chorus?.value)
    }

    @Test
    fun onlyTheFailedPartIsRetriedAfterTheOtherAbsenceWasConfirmedAgain() = runTest {
        for (failed in listOf("chorus", "mood")) {
            val port = port()
            val lookup = PlatformInsightLookup(port)
            val key = song.stableKey()
            lookup.refresh(key, song, both.parts)
            advanceTimeBy(PlatformInsightLookup.EMPTY_ANSWER_TTL_MS + 1)
            if (failed == "chorus") port.chorusAnswer = { throw IOException() }
            else port.moodAnswer = { throw IOException() }
            lookup.refresh(key, song, both.parts)
            port.answerAll()
            repeat(2) { lookup.refresh(key, song, both.parts) }
            assertEquals(listOf("chorus", "mood", "chorus", "mood", failed), port.asked)
        }
    }

    @Test
    fun fillingOnePartDoesNotRestartTheOtherAbsencesLifetime() = runTest {
        val port = port()
        val lookup = PlatformInsightLookup(port)
        val key = song.stableKey()
        lookup.refresh(key, song, onlyMood.parts)
        advanceTimeBy(PlatformInsightLookup.EMPTY_ANSWER_TTL_MS)
        port.answerAll()
        lookup.refresh(key, song, both.parts)
        assertEquals(listOf("mood", "chorus"), port.asked)
        advanceTimeBy(1)
        repeat(2) { lookup.refresh(key, song, both.parts) }
        assertEquals(listOf("mood", "chorus", "mood"), port.asked)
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
        port.assertPlatformAnswerForgotten()
    }

    /** 暂停时清除匹配，统计仍按歌曲读取记录，旧匹配的情绪不能一直算到下次播放。 */
    @Test
    fun clearedMatchIsForgottenEvenWhilePaused() = runTest {
        val port = port().apply { answerAll() }
        val current = MutableStateFlow<SongItem?>(song)
        owner(port).observe(backgroundScope, current, MutableStateFlow(both))
        advanceTimeBy(5_000)
        assertNotNull(port.record(InsightSource.Netease))
        port.isPlaying.value = false
        port.subject = null
        current.value = song.copy(name = "cleared")
        advanceTimeBy(1_000)
        port.assertPlatformAnswerForgotten()
    }

    /** 这台设备没匹配过这首歌，情绪是从匹配过的设备同步来的，播放时不能当成换了匹配 */
    @Test
    fun aMoodFromAnotherDeviceSurvivesPlayingAnUnmatchedSong() = runTest {
        val port = port().apply { subject = null }
        val lookup = PlatformInsightLookup(port)
        val key = song.stableKey() to InsightSource.Netease
        val learned = TrackInsightRecord(InsightSource.Netease, null, InsightAnswer(mood), subject = "9", revision = 2, updatedAt = 0)
        port.saved[key] = learned
        lookup.discardRematched(key.first, song)
        assertEquals(learned, port.saved[key])
        port.saved[key] = learned.copy(audioMs = 60_000)
        lookup.discardRematched(key.first, song)
        port.assertPlatformAnswerForgotten()
        port.saved[key] = learned
        port.subject = "1"
        lookup.discardRematched(key.first, song)
        port.assertPlatformAnswerForgotten("1")
    }

    /** 同步来的情绪和“从来没匹配过”的记录长得一样，只能靠匹配刚刚没了这件事认出来 */
    @Test
    fun aMoodFromAnotherDeviceGoesWithTheClearedMatchEvenWhilePaused() = runTest {
        val learned = TrackInsightRecord(InsightSource.Netease, null, InsightAnswer(mood), subject = "1", revision = 2, updatedAt = 0)
        for (matchedBefore in listOf(true, false)) {
            val port = port().apply { isPlaying.value = false; if (!matchedBefore) subject = null }
            val current = MutableStateFlow<SongItem?>(song)
            owner(port).observe(backgroundScope, current, MutableStateFlow(both))
            advanceTimeBy(1_000)
            port.saved[song.stableKey() to InsightSource.Netease] = learned
            port.subject = "1"
            current.value = song.copy(name = "matched")
            advanceTimeBy(1_000)
            assertEquals(learned, port.record(InsightSource.Netease))
            port.subject = null
            current.value = song.copy(name = "cleared")
            advanceTimeBy(1_000)
            port.assertPlatformAnswerForgotten()
        }
    }

    /** 一次都没问过平台也要记下来，否则旧匹配的情绪会从其他设备同步回来 */
    @Test
    fun leavingAMatchIsRememberedEvenBeforeTheFirstAnswer() = runTest {
        for (next in listOf(null, "9")) {
            val port = port().apply { isPlaying.value = false }
            val current = MutableStateFlow<SongItem?>(song)
            owner(port).observe(backgroundScope, current, MutableStateFlow(both))
            advanceTimeBy(1_000)
            assertNull(port.record(InsightSource.Netease))
            port.subject = next
            current.value = song.copy(name = "changed")
            advanceTimeBy(1_000)
            assertNotNull(port.record(InsightSource.Netease))
            port.assertPlatformAnswerForgotten(next)
        }
    }

    private fun FakePort.assertPlatformAnswerForgotten(subject: String? = null) {
        val left = record(InsightSource.Netease)
        assertNull(left?.chorus)
        assertNull(left?.mood)
        assertEquals(subject, left?.subject)
    }

    /** “版本不符”只对当时的时长成立；记下来免得每次播放都去问，但时长改对之后要重新核对。 */
    @Test
    fun versionMismatchIsCheckedAgainOnceTheLengthChanges() = runTest {
        val port = port().apply { answerAll(); resolves = { it.durationMs == 60_000L } }
        val owner = owner(port)
        val wrong = song.copy(durationMs = 63_000L)
        repeat(2) { owner.ensure(wrong, both) }
        assertEquals(1, port.resolveCalls)
        assertEquals(InsightAnswer<TrackChorus>(null), port.record(InsightSource.Netease)?.chorus)
        owner.ensure(song, both)
        assertEquals(chorus, port.record(InsightSource.Netease)?.chorus?.value)
    }

    @Test
    fun unknownLengthIsNotAMismatch() = runTest {
        val port = port().apply { answerAll(); resolves = { it.durationMs > 0L } }
        owner(port).ensure(song.copy(durationMs = 0L), both)
        assertNull(port.record(InsightSource.Netease))
    }

    /** 有些歌开播后才从播放器得到时长；补上之后就要去核对版本，不能等到下次播放。 */
    @Test
    fun lengthLearnedWhilePlayingReachesThePlatform() = runTest {
        val port = port().apply { answerAll(); resolves = { it.durationMs > 0L }; playingMs = 0L }
        val current = MutableStateFlow<SongItem?>(song.copy(durationMs = 0L))
        owner(port).observe(backgroundScope, current, MutableStateFlow(both))
        advanceTimeBy(1_000)
        current.value = song
        port.playingMs = song.durationMs
        advanceTimeBy(5_000)
        assertEquals(chorus, port.record(InsightSource.Netease)?.chorus?.value)
        assertEquals(60_000L, port.record(InsightSource.Netease)?.audioMs)

        // 之后的小幅修正不算换了录音，不必再来一遍
        current.value = song.copy(durationMs = 60_400L)
        advanceTimeBy(5_000)
        assertEquals(1, port.resolveCalls)
        assertEquals(1, port.decodeCalls)
    }

    /** 只补上歌曲时长、播放器时长早已知道时，也要重新询问。 */
    @Test
    fun lengthAddedLaterIsEnoughToAskThePlatform() = runTest {
        val port = port().apply { answerAll(); resolves = { it.durationMs > 0L } }
        val current = MutableStateFlow<SongItem?>(song.copy(durationMs = 0L))
        owner(port).observe(backgroundScope, current, MutableStateFlow(both))
        advanceTimeBy(5_000)
        assertNull(port.record(InsightSource.Netease))
        current.value = song
        advanceTimeBy(5_000)
        assertEquals(chorus, port.record(InsightSource.Netease)?.chorus?.value)
        assertEquals(1, port.decodeCalls)
    }

    /** 下载的文件与正在播放的不是同一版录音时，后台连解码都不必做。 */
    @Test
    fun backgroundAnalysisYieldsToTheRecordingBeingPlayed() = runTest {
        val port = port()
        val background = LocalInsightAnalysis(port, StandardTestDispatcher(testScheduler), background = true)
        suspend fun refresh() = background.refresh(song.stableKey(), song, both.parts, allowNetworkLyrics = false) { TrackAudio.Local("file:///a") }
        port.playingMs = 0L
        refresh()
        assertEquals(listOf(false), port.overwrites)
        val key = song.stableKey() to InsightSource.Local
        port.saved[key] = requireNotNull(port.saved[key]).copy(mood = null, audioMs = 90_000L)
        refresh()
        assertEquals(1, port.decodeCalls)
        assertNull(port.record(InsightSource.Local)?.mood)
    }

    /** 换了音源后录音长短不同，之前算好的时间点对不上，要按实际播放的音频重算。 */
    @Test
    fun replacedRecordingIsAnalysedAgain() = runTest {
        val port = port()
        val owner = owner(port)
        owner.ensure(song, both)
        port.playingMs = 72_000L
        port.decodedSeconds = 72
        owner.ensure(song, both)
        assertEquals(2, port.decodeCalls)
        assertEquals(72f, (port.record(InsightSource.Local)?.audioMs ?: 0L) / 1_000f, 1f)
    }

    /** 缓存里的格式读不了，下载成文件之后可能就能读，不能一直记着之前的失败。 */
    @Test
    fun failureIsRememberedForThatAudioOnly() = runTest {
        val port = port().apply { unreadable = audio }
        val owner = owner(port)
        repeat(2) { owner.ensure(song, both) }
        assertEquals(1, port.decodeCalls)
        port.audio = "file:///downloaded"
        owner.ensure(song, both)
        assertNotNull(port.record(InsightSource.Local))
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

    /** 解码已经完成、分析才到一半时开了省电，也要停下，而不是算作这段音频读不了。 */
    @Test
    fun powerSavingDuringAnalysisPausesAndThenStartsOver() = runTest {
        val port = port().apply { powerSavingStartsAfterChecks = 40 }
        owner(port).observe(backgroundScope, MutableStateFlow(song), MutableStateFlow(both))
        advanceTimeBy(60_000)
        assertEquals(1, port.decodeCalls)
        assertNull(port.record(InsightSource.Local))
        port.defer = false
        advanceTimeBy(10_000)
        assertEquals(2, port.decodeCalls)
        assertNotNull(port.record(InsightSource.Local))
    }

    /** 播到一半换了音源，歌曲身份和匹配都没变，也要按新的录音重新分析。 */
    @Test
    fun recordingReplacedWhilePlayingIsAnalysedAgain() = runTest {
        val port = port()
        owner(port).observe(backgroundScope, MutableStateFlow(song), MutableStateFlow(both))
        advanceTimeBy(10_000)
        assertEquals(1, port.decodeCalls)
        port.playingMs = 61_000L
        advanceTimeBy(10_000)
        assertEquals("时长的小幅修正不算换了录音", 1, port.decodeCalls)
        port.decodedSeconds = 90
        port.playingMs = 0L
        port.playingMs = 90_000L
        advanceTimeBy(10_000)
        assertEquals(2, port.decodeCalls)
        assertEquals(90f, (port.record(InsightSource.Local)?.audioMs ?: 0L) / 1_000f, 1f)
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
