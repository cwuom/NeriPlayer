package moe.ouom.neriplayer.data.stats.insight

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.stats.toEntity
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.stats.PlaybackStatBucket
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsTimeRange
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackInsightRepositoryTest {
    private val day = 86_400_000L
    private val monday = 1_794_830_400_000L

    private fun withRepository(block: suspend (NeriUserDataDatabase, TrackInsightRepository) -> Unit) = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).allowMainThreadQueries().build()
        try {
            block(database, TrackInsightRepository({ database }))
        } finally {
            database.close()
        }
    }

    private fun record(
        source: InsightSource, chorus: TrackChorus? = null, mood: TrackMood? = null, revision: Int = 1, audioMs: Long? = null
    ) = TrackInsightRecord(source, InsightAnswer(chorus), InsightAnswer(mood), audioMs = audioMs, revision = revision, updatedAt = 1_000L)

    /** 终点不落在整半秒上，代表平台的精确标注 */
    private fun chorus(start: Long, source: InsightSource) = TrackChorus(ChorusSpan(start, start + 20_123), source = source)
    private fun mood(mood: MusicMood?, source: InsightSource, vararg tags: String) =
        TrackMood(listOfNotNull(mood?.let { MoodShare(it, 1f) }), tags.toList(), source = source)

    @Test
    fun `missing half of the preferred source is filled from the other one`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Netease, null, mood(null, InsightSource.Netease, "流行")))
        repository.save("a", record(InsightSource.Local, chorus(50_000, InsightSource.Local), mood(MusicMood.Sad, InsightSource.Local)))
        val found = repository.observe("a", InsightSource.Netease).first()
        assertEquals(InsightSource.Local, found.chorus?.source)
        assertEquals(MusicMood.Sad, found.mood?.moods?.single()?.mood)
        assertEquals("平台的曲风不应被本地空标签盖掉", listOf("流行"), found.mood?.tags)
    }

    @Test
    fun `switching the source changes the answer without another analysis`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Netease, chorus(30_000, InsightSource.Netease)))
        repository.save("a", record(InsightSource.Local, chorus(60_000, InsightSource.Local)))
        assertEquals(30_000L, repository.observe("a", InsightSource.Netease).first().chorus?.main?.startMs)
        assertEquals(60_000L, repository.observe("a", InsightSource.Local).first().chorus?.main?.startMs)
    }

    @Test
    fun `both sources are combined when the song is read`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Netease, chorus(30_000, InsightSource.Netease), mood(MusicMood.Sad, InsightSource.Netease)))
        repository.save("a", record(InsightSource.Local, chorus(90_000, InsightSource.Local), mood(MusicMood.Lonely, InsightSource.Local)))
        val found = repository.observe("a", InsightSource.Netease).first()
        assertEquals(30_000L, found.chorus?.main?.startMs)
        assertEquals(listOf(90_000L), found.chorus?.others?.map { it.startMs })
        assertEquals(listOf(MusicMood.Sad, MusicMood.Lonely), found.mood?.moods?.map { it.mood })
        assertEquals("单独读取某个来源时不合成", emptyList<ChorusSpan>(), repository.find("a", InsightSource.Netease)?.chorus?.value?.others)
    }

    @Test
    fun `empty record is remembered as not listed`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Netease, revision = 3))
        val record = repository.find("a", InsightSource.Netease)
        assertEquals(3, record?.revision)
        assertEquals(InsightAnswer<TrackChorus>(null), record?.chorus)
        assertEquals(InsightAnswer<TrackMood>(null), record?.mood)
        assertNull(repository.find("a", InsightSource.Local))
        assertTrue(repository.observeMoods(listOf("a", "b"), InsightSource.Netease).first().isEmpty())
    }

    @Test
    fun `part that was never asked differs from a confirmed absence`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Local, chorus(50_000, InsightSource.Local)).copy(mood = null, subject = "7"))
        val found = repository.find("a", InsightSource.Local)
        assertEquals(50_000L, found?.chorus?.value?.main?.startMs)
        assertNull(found?.mood)
        assertEquals("7", found?.subject)
    }

    @Test
    fun `chorus of another recording is replaced by one that fits the playing audio`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Netease, chorus(30_000, InsightSource.Netease), audioMs = 200_000))
        repository.save("a", record(InsightSource.Local, chorus(48_000, InsightSource.Local), audioMs = 218_300))
        suspend fun start(playing: Long?) =
            repository.observe("a", InsightSource.Netease, playingMs = playing).first().chorus?.main?.startMs
        assertEquals(30_000L, start(200_400))
        assertEquals("时长未知时不作判断", 30_000L, start(null))
        assertEquals(48_000L, start(218_000))
        assertNull("两个版本都对不上", start(260_000))
    }

    /** 播放中的分析与充电时的后台分析各算了一项，后写的不能盖掉先写的。 */
    @Test
    fun `parts saved separately do not overwrite each other`() = withRepository { _, repository ->
        val whole = record(InsightSource.Local, chorus(50_000, InsightSource.Local), mood(MusicMood.Sad, InsightSource.Local, "民谣"), audioMs = 200_000)
        repository.save("a", whole.copy(mood = null))
        repository.save("a", whole.copy(chorus = null))
        val both = requireNotNull(repository.find("a", InsightSource.Local))
        assertEquals(50_000L, both.chorus?.value?.main?.startMs)
        assertEquals(MusicMood.Sad, both.mood?.value?.moods?.single()?.mood)

        repository.save("a", whole.copy(chorus = null, audioMs = 260_000))
        assertNull("换了录音，原来的时间点作废", repository.find("a", InsightSource.Local)?.chorus)
        repository.save("a", whole.copy(mood = null, audioMs = 260_000, revision = 2))
        assertNull("旧版算法的结论作废", repository.find("a", InsightSource.Local)?.mood)
    }

    /** 后台分析的是下载的文件，可能是另一版录音；它提交得再晚，也不能换掉按实际播放的音频算出的结论。 */
    @Test
    fun `late background result does not replace another recording`() = withRepository { _, repository ->
        val playing = record(InsightSource.Local, chorus(50_000, InsightSource.Local), audioMs = 200_000).copy(mood = null)
        val downloaded = record(InsightSource.Local, chorus(70_000, InsightSource.Local), mood(MusicMood.Sad, InsightSource.Local), audioMs = 260_000)
        suspend fun stored() = requireNotNull(repository.find("a", InsightSource.Local))
        repository.save("a", playing)
        repository.save("a", downloaded, overwrite = false)
        assertEquals(50_000L, stored().chorus?.value?.main?.startMs)
        assertNull(stored().mood)

        repository.save("a", downloaded.copy(chorus = null, audioMs = 201_000), overwrite = false)
        assertEquals("同一版录音可以补上缺的一项", 50_000L, stored().chorus?.value?.main?.startMs)
        assertEquals(MusicMood.Sad, stored().mood?.value?.moods?.single()?.mood)

        repository.save("a", downloaded.copy(revision = 2), overwrite = false)
        assertEquals("旧版算法的结论不必保留", 70_000L, stored().chorus?.value?.main?.startMs)
    }

    @Test
    fun `a mood upgrade preserves compatible chorus answers and respects the playing recording`() =
        withRepository { _, repository ->
            val source = InsightSource.Local
            val playing = record(source, chorus(50_000, source), mood(MusicMood.Calm, source), 3, 200_000)
            val updated = record(source, mood = mood(MusicMood.Happy, source), revision = 4, audioMs = 201_000)
                .copy(chorus = null)
            repository.save("a", playing)
            repository.save("a", updated.copy(audioMs = 260_000), overwrite = false)
            assertEquals(3, repository.find("a", source)?.revision)
            repository.save("a", updated, overwrite = false)
            val stored = requireNotNull(repository.find("a", source))
            assertEquals(4, stored.revision)
            assertEquals(playing.chorus, stored.chorus)
            assertEquals(updated.mood, stored.mood)
            repository.save("a", playing)
            assertEquals(stored, repository.find("a", source))

            repository.save("b", playing)
            repository.save("b", updated.copy(audioMs = 260_000))
            assertNull(repository.find("b", source)?.chorus)
        }

    @Test
    fun `upgrading to v5 carries the same chorus through direct and incremental updates`() = withRepository { _, repository ->
        val local = InsightSource.Local
        val original = record(local, chorus(12_000, local), mood(MusicMood.Sad, local), 3, 60_000)
        val intermediate = record(local, mood = mood(MusicMood.Calm, local), revision = 4, audioMs = 61_000).copy(chorus = null)
        val latest = record(local, mood = mood(MusicMood.Happy, local), revision = 5, audioMs = 62_000).copy(chorus = null)
        for (key in listOf("direct", "incremental")) {
            repository.save(key, original)
            if (key == "incremental") repository.save(key, intermediate)
            repository.save(key, latest, overwrite = false)
            repository.save(key, intermediate)
            assertEquals(original.copy(mood = latest.mood, revision = 5), repository.find(key, local))
        }
    }

    @Test
    fun `chorus reuse is limited to compatible local upgrades`() {
        val previous = record(InsightSource.Local, mood = mood(MusicMood.Sad, InsightSource.Local), revision = 4)
        assertEquals(previous.copy(mood = null, revision = 5), previous.reusableAt(5))
        val current = TrackInsightRecord.LOCAL_REVISION
        assertEquals(previous.copy(mood = null, revision = current), previous.reusableAt(current))
        assertNull(previous.reusableAt(current + 1))
        assertNull(previous.reusableAt(3))
        assertNull(previous.copy(source = InsightSource.Netease).reusableAt(5))
    }

    @Test
    fun `v6 refreshes only the mood of a recording already analyzed by v5`() = withRepository { _, repository ->
        val local = InsightSource.Local
        val old = record(local, mood = mood(MusicMood.Sad, local), revision = 5, audioMs = 60_000).copy(chorus = null)
        val chorusOnly = record(local, chorus(12_000, local), revision = 6, audioMs = 61_000).copy(mood = null)
        repository.save("song", old)
        repository.save("song", chorusOnly, overwrite = false)
        val known = requireNotNull(repository.find("song", local))
        assertEquals(chorusOnly.copy(mood = old.mood, revision = 5), known)
        assertEquals(chorusOnly, known.reusableAt(6))
        val refresh = old.copy(mood = InsightAnswer(mood(MusicMood.Tense, local)), revision = 6)
        repository.save("song", refresh, overwrite = false)
        assertEquals(chorusOnly.copy(mood = refresh.mood), repository.find("song", local))
    }

    @Test
    fun `filling a missing chorus keeps the previous local mood until it can be refreshed`() = withRepository { _, repository ->
        val local = InsightSource.Local
        val previous = record(local, mood = mood(MusicMood.Sad, local), revision = 4, audioMs = 60_000).copy(chorus = null)
        val chorusOnly = record(local, chorus(12_000, local), revision = 5, audioMs = 61_000).copy(mood = null)
        val moodOnly = record(local, mood = mood(MusicMood.Happy, local), revision = 5, audioMs = 62_000).copy(chorus = null)
        for (overwrite in listOf(true, false)) {
            val key = overwrite.toString()
            repository.save(key, previous)
            repository.save(key, chorusOnly, overwrite)
            repository.save(key, chorusOnly)
            val stored = requireNotNull(repository.find(key, local))
            assertEquals(chorusOnly.copy(mood = previous.mood, revision = 4), stored)
            assertEquals(chorusOnly, stored.reusableAt(5))
            repository.save(key, moodOnly, overwrite = false)
            repository.save(key, chorusOnly, overwrite = false)
            assertEquals(chorusOnly.copy(mood = moodOnly.mood), repository.find(key, local))
        }
        repository.save("different", previous)
        repository.save("different", chorusOnly.copy(audioMs = 90_000))
        assertNull(repository.find("different", local)?.mood)
    }

    @Test
    fun `refreshing platform tags keeps the duration used to locate the chorus`() = withRepository { _, repository ->
        val source = InsightSource.Netease
        val previous = record(source, chorus(12_000, source), mood(null, source, "心碎"), 1, 60_000).copy(subject = "7")
        val refresh = record(source, mood = mood(MusicMood.Heartbroken, source), revision = 2, audioMs = 61_400)
            .copy(subject = "7", chorus = null)
        repository.save("a", previous)
        repository.save("a", refresh)
        assertEquals(previous.copy(mood = refresh.mood, revision = 2), repository.find("a", source))
        assertEquals(previous.chorus?.value, repository.observe("a", source, "7", 59_000).first().chorus)
        assertNull(repository.observe("a", source, "7", 62_000).first().chorus)
    }

    @Test
    fun `a platform mood upgrade preserves the age of the negative chorus answer`() = withRepository { _, repository ->
        val source = InsightSource.Netease
        val previous = record(source, mood = mood(MusicMood.Sad, source, "心碎"), audioMs = 60_000)
        val refresh = record(source, mood = mood(MusicMood.Heartbroken, source), revision = 2, audioMs = 61_000)
            .copy(chorus = null, updatedAt = previous.updatedAt + 15 * day)
        repository.save("a", previous)
        repository.save("a", refresh)
        assertEquals(previous.copy(mood = refresh.mood, revision = 2), repository.find("a", source))
        repository.save("a", refresh.copy(subject = "different"))
        assertEquals(refresh.copy(subject = "different"), repository.find("a", source))
    }

    @Test
    fun `retrying an expired empty mood keeps its genre and tempo alongside a fresh empty chorus`() =
        withRepository { _, repository ->
            val source = InsightSource.Netease
            val genre = mood(null, source, "流行").copy(bpm = 110)
            val previous = record(source, mood = genre, revision = 2, audioMs = 60_000)
            val chorusOnly = previous.copy(mood = null, updatedAt = previous.updatedAt + 15 * day)
            repository.save("a", previous)
            repository.save("a", chorusOnly)
            assertEquals(chorusOnly, repository.find("a", source))
            assertEquals(genre, repository.observe("a", source).first().mood)
            repository.save("a", chorusOnly.copy(updatedAt = chorusOnly.updatedAt + 15 * day))
            assertEquals(genre, repository.observe("a", source).first().mood)
            repository.save("b", previous)
            repository.save("b", chorusOnly.copy(audioMs = 90_000))
            assertNull(repository.observe("b", source).first().mood)
        }

    @Test
    fun `a mood refresh cannot move the chorus to a different playback duration`() = withRepository { _, repository ->
        val local = InsightSource.Local
        val original = record(local, chorus(12_000, local), mood(MusicMood.Calm, local), 3, 60_000)
        val analysis = record(local, mood = mood(MusicMood.Happy, local), revision = 4, audioMs = 65_000)
            .copy(chorus = null)
        val playing = repository.observe("a", local, playingMs = 55_000)
        repository.save("a", original)
        assertEquals(original.chorus?.value, playing.first().chorus)
        repository.save("a", analysis, overwrite = false)
        val refreshed = playing.first()
        assertEquals(original.chorus?.value, refreshed.chorus)
        assertEquals(analysis.mood?.value, refreshed.mood)
        assertEquals(60_000L, repository.find("a", local)?.audioMs)
        assertNull(repository.observe("a", local, playingMs = 70_000).first().chorus)
        repository.save("a", analysis.copy(audioMs = 70_000), overwrite = false)
        assertEquals(60_000L, repository.find("a", local)?.audioMs)
    }

    @Test
    fun `late full analysis only fills missing parts after a foreground write`() = withRepository { _, repository ->
        val local = InsightSource.Local
        val playing = record(local, chorus(12_000, local), revision = 4, audioMs = 60_000).copy(mood = null)
        val queued = record(local, chorus(18_000, local), mood(MusicMood.Happy, local), 4, 65_000)
        repository.save("a", playing)
        repository.save("a", queued, overwrite = false)
        val expected = playing.copy(mood = queued.mood)
        assertEquals(expected, repository.find("a", local))
        repository.save("a", queued.copy(mood = InsightAnswer(null), updatedAt = 2_000), overwrite = false)
        assertEquals(expected, repository.find("a", local))
        repository.save("a", queued)
        assertEquals(queued, repository.find("a", local))
    }

    @Test
    fun `updating only the chorus cannot promote an old mood or lose a negative chorus answer`() {
        val source = InsightSource.Local
        val old = record(source, mood = mood(MusicMood.Sad, source), revision = 3)
        val update = record(source, revision = 4)
        assertNull(update.copy(mood = null).completedBy(old).mood)
        assertEquals(InsightAnswer(null), update.copy(chorus = null).completedBy(old).chorus)
        assertNull(update.copy(chorus = null).completedBy(old.copy(revision = 2)).chorus)
    }

    @Test
    fun `answer taken from another platform track is withheld`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Netease, chorus(30_000, InsightSource.Netease)).copy(subject = "7"))
        repository.save("a", record(InsightSource.Local, chorus(60_000, InsightSource.Local)))
        suspend fun start(subject: String?) = repository.observe("a", InsightSource.Netease, subject).first().chorus?.main?.startMs
        assertEquals(30_000L, start("7"))
        assertEquals("换成别的匹配", 60_000L, start("9"))
        assertEquals("清除了匹配", 60_000L, start(null))
    }

    /** 同一毫秒内的两次写入行数和时间都不变，曾经漏掉后一次。 */
    @Test
    fun `every write is announced`() = withRepository { _, repository ->
        coroutineScope {
            val announced = Channel<Int>(Channel.UNLIMITED)
            val subscription = launch { repository.observeChanges().collect(announced::send) }
            announced.receive()
            for (mood in listOf(MusicMood.Sad, MusicMood.Happy)) {
                repository.save("a", record(InsightSource.Local, mood = mood(mood, InsightSource.Local)))
                announced.receive()
            }
            subscription.cancel()
        }
    }

    @Test
    fun `a changed match discards only the platform answer`() = withRepository { _, repository ->
        repository.save("a", record(InsightSource.Netease, chorus(30_000, InsightSource.Netease)))
        repository.save("a", record(InsightSource.Local, chorus(40_000, InsightSource.Local)))
        repository.rematch("a", "9", 5L)
        val expected = TrackInsightRecord(InsightSource.Netease, null, null, "9", revision = InsightSource.Netease.revision, updatedAt = 5L)
        assertEquals(expected, repository.find("a", InsightSource.Netease))
        assertEquals(40_000L, repository.observe("a", InsightSource.Netease, "9").first().chorus?.main?.startMs)
    }

    @Test
    fun `mood listening follows the selected period`() = withRepository { database, repository ->
        val sad = track("sad", 4_000, monday)
        val happy = track("happy", 6_000, monday + 7 * day)
        val unknown = track("unknown", 1_000, monday)
        listOf(sad, happy, unknown).let { tracks ->
            database.playbackStatsDao().upsertStats(tracks.map { it.toEntity() })
            database.playbackStatsDao().upsertBuckets(tracks.map { bucket(it).toEntity() })
        }
        repository.save("sad", record(InsightSource.Local, mood = mood(MusicMood.Sad, InsightSource.Local)))
        repository.save("happy", record(InsightSource.Local, mood = mood(MusicMood.Happy, InsightSource.Local)))

        val week = PlaybackStatsQuery(range = PlaybackStatsTimeRange(monday, monday + day))
        val inWeek = repository.readMoodListening(week, InsightSource.Netease)
        assertEquals(listOf(MusicMood.Sad), inWeek.moods.map { it.mood })
        assertEquals(1, inWeek.analyzedTracks)
        assertEquals(2, inWeek.totalTracks)
        assertEquals(listOf(MoodTrackListening("sad", 4_000)), inWeek.moods.single().tracks)

        val all = repository.readMoodListening(PlaybackStatsQuery(), InsightSource.Netease)
        assertEquals(listOf(MusicMood.Happy, MusicMood.Sad), all.moods.map { it.mood })
        assertEquals(0.6f, all.moods.first().share, 1e-4f)
    }

    @Test
    fun `every analyzed song can be read at once`() = withRepository { database, repository ->
        repository.save("both", record(InsightSource.Netease, null, mood(null, InsightSource.Netease, "流行")))
        repository.save("both", record(InsightSource.Local, null, mood(MusicMood.Sad, InsightSource.Local)))
        repository.save("tags only", record(InsightSource.Netease, null, mood(null, InsightSource.Netease, "爵士")))
        repository.save("no answer", record(InsightSource.Netease))
        repository.save("chorus only", record(InsightSource.Local, chorus(50_000, InsightSource.Local)))

        val moods = repository.readAllMoods(InsightSource.Netease)
        assertEquals(setOf("both", "tags only"), moods.keys)
        assertEquals(MusicMood.Sad, moods.getValue("both").moods.single().mood)
        assertEquals(listOf("流行"), moods.getValue("both").tags)

        database.playbackStatsDao().upsertStats(
            listOf(track("both", 1_000, monday), track("tags only", 1_000, monday + day), track("no answer", 1_000, monday)).map { it.toEntity() }
        )
        assertEquals(listOf("tags only" to "tags only", "both" to "both"), repository.readPlayedWithMood().map { (key, song) -> key to song.name })
    }

    private fun track(key: String, listenMs: Long, at: Long) = TrackStat(
        identityKey = key, id = key.hashCode().toLong(), name = key, artist = "artist", album = "album", albumId = 1L,
        coverUrl = null, durationMs = 200_000L, totalListenMs = listenMs, playCount = 1, lastPlayedAt = at, firstPlayedAt = at,
        mediaUri = null, localFilePath = null, localFileName = null,
        customName = null, customArtist = null, customCoverUrl = null
    )

    private fun bucket(track: TrackStat) = PlaybackStatBucket(
        dayStartAt = track.firstPlayedAt, identityKey = track.identityKey, id = track.id, name = track.name,
        artist = track.artist, album = track.album, albumId = track.albumId, coverUrl = null, durationMs = track.durationMs,
        totalListenMs = track.totalListenMs, playCount = 1, lastPlayedAt = track.lastPlayedAt, firstPlayedAt = track.firstPlayedAt,
        mediaUri = null, localFilePath = null, localFileName = null,
        customName = null, customArtist = null, customCoverUrl = null
    )
}
