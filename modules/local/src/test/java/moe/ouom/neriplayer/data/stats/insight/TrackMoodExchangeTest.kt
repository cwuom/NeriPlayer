package moe.ouom.neriplayer.data.stats.insight

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import com.google.gson.stream.JsonWriter
import java.io.IOException
import java.io.StringWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.stats.PlaybackStatsRoomStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsSyncCounterSnapshot
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.mapping.fromSongItem
import moe.ouom.neriplayer.data.sync.merge.stats.SyncTrackMoodPolicy
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackBucketOrder
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** 一台设备认出来的情绪，跟着收听统计到另一台 */
@RunWith(AndroidJUnit4::class)
class TrackMoodExchangeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val databases = mutableListOf<NeriUserDataDatabase>()
    private val datasets by lazy { FileSyncPlaybackDatasetStore(temporary.newFolder()) }

    private class Device(val database: NeriUserDataDatabase, val stats: PlaybackStatsRepository) {
        val store = PlaybackStatsRoomStore(database)
        val insights = TrackInsightRepository({ database })
        suspend fun row(key: String, source: InsightSource) = database.trackInsightDao().find(key, source.storageKey)
    }

    @After fun close() = databases.forEach(NeriUserDataDatabase::close)

    private suspend fun TestScope.device(name: String): Device {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build().also(databases::add)
        val store = PlaybackStatsRoomStore(database)
        store.importLegacyAndPromote(emptyList(), emptyList(), PlaybackStatsSyncCounterSnapshot(), 0, 0)
        return Device(database, PlaybackStatsRepository(context, store, backgroundScope) { name })
    }

    private suspend fun Device.listen(id: Long) = listen(SongItem(id, "Song $id", "Artist", "Netease - Album", 0, 180_000, null))

    private suspend fun Device.listen(song: SongItem) = stats.recordListenDeltaNow(
        song, 60_000, 1,
        scheduleSync = false, eventId = "event-${song.id}", playedAt = 1_704_153_600_000L + song.id, playedZone = "UTC"
    )

    /** 一首 B 站的歌，歌词匹配到网易云的 [match] */
    private fun video(match: String?) = SongItem(
        7, "Song", "Artist", "Bilibili", 0, 180_000, null,
        matchedLyricSource = match?.let { MusicPlatform.CLOUD_MUSIC }, matchedSongId = match
    )

    private suspend fun Device.tracks(): List<SyncTrackStat> = datasets.newOrderedSink().use { sink ->
        stats.captureSyncSnapshot(sink)
        sink.seal().use { source -> source.openTracks().use { it.nextPage() } }
    }

    private suspend fun Device.sendTo(other: Device, library: SyncData = SyncData()) = datasets.newOrderedSink().use { sink ->
        val captured = stats.captureSyncSnapshot(sink)
        sink.seal().use { source ->
            val revision = checkNotNull(other.store.readPrimaryState()).revision
            assertTrue(other.stats.applySyncSnapshot(source, captured.clearedAt, revision))
            other.stats.learnMoods(source, TrackMatches.of(library))
        }
    }

    private fun record(
        source: InsightSource, mood: MusicMood?, chorus: InsightAnswer<TrackChorus>? = null, subject: String? = null, revision: Int = source.revision
    ) = TrackInsightRecord(
        source, chorus, InsightAnswer(mood?.let { TrackMood(listOf(MoodShare(it, 1f)), listOf("流行"), 96, source) }), subject, revision = revision, updatedAt = 1_000L
    )

    private val chorus = InsightAnswer(TrackChorus(ChorusSpan(50_000, 70_000), source = InsightSource.Local))

    @Test
    fun `moods found on one device show up on the other`() = runTest {
        val phone = device("phone")
        val tablet = device("tablet")
        phone.listen(7)
        phone.listen(8)
        val (first, second) = phone.tracks().map(SyncTrackStat::identityKey)
        phone.insights.save(first, record(InsightSource.Netease, MusicMood.Sad, subject = "7"))
        phone.insights.save(first, record(InsightSource.Local, MusicMood.Calm))
        phone.insights.save(second, record(InsightSource.Netease, null, subject = "8"))

        assertEquals(listOf(listOf("local", "netease"), emptyList<String>()), phone.tracks().map { track -> track.moods.map { it.source } })
        phone.sendTo(tablet)

        assertEquals(phone.tracks().map { it.moods }, tablet.tracks().map { it.moods })
        assertEquals("7", tablet.row(first, InsightSource.Netease)?.subject)
        assertNull(tablet.row(first, InsightSource.Netease)?.chorus)
        assertNull("an empty answer stays on the device that asked", tablet.row(second, InsightSource.Netease))
    }

    @Test
    fun `an older answer is replaced without touching the chorus next to it`() = runTest {
        for (revision in 3..5) {
            val phone = device("phone")
            val tablet = device("tablet")
            phone.listen(7)
            val key = phone.tracks().single().identityKey
            tablet.insights.save(key, record(InsightSource.Local, MusicMood.Happy, chorus, revision = revision).copy(audioMs = 180_000))
            val before = checkNotNull(tablet.row(key, InsightSource.Local))
            phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm))

            phone.sendTo(tablet)

            val wanted = checkNotNull(phone.row(key, InsightSource.Local))
            assertEquals(before.copy(moods = wanted.moods, revision = wanted.revision), tablet.row(key, InsightSource.Local))
        }
    }

    /** 第 1、2 版的高潮算法已经换掉，跟着情绪标成最新的话就再也不会重算 */
    @Test
    fun `a chorus found by a retired algorithm is looked for again`() = runTest {
        val phone = device("phone")
        val tablet = device("tablet")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        tablet.insights.save(key, record(InsightSource.Local, MusicMood.Happy, chorus, revision = 2).copy(audioMs = 180_000))
        phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm))

        phone.sendTo(tablet)

        val learned = checkNotNull(tablet.insights.find(key, InsightSource.Local))
        assertNull(learned.chorus)
        assertNull(learned.audioMs)
        assertEquals(MusicMood.Calm, learned.mood?.value?.moods?.single()?.mood)
    }

    @Test
    fun `an answer from a newer version is not replaced by an older one`() = runTest {
        val phone = device("phone")
        val tablet = device("tablet")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        tablet.insights.save(key, record(InsightSource.Local, null, chorus, revision = InsightSource.Local.revision + 1))
        val before = tablet.row(key, InsightSource.Local)
        phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm))

        phone.sendTo(tablet)

        assertEquals(before, tablet.row(key, InsightSource.Local))
    }

    @Test
    fun `a tempo without a mood travels too`() = runTest {
        val phone = device("phone")
        val tablet = device("tablet")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        val tempo = record(InsightSource.Local, null).copy(mood = InsightAnswer(TrackMood(emptyList(), emptyList(), 128, InsightSource.Local)))
        phone.insights.save(key, tempo)

        phone.sendTo(tablet)

        assertEquals(128, tablet.row(key, InsightSource.Local)?.bpm)
    }

    /** 清除匹配之后，归档里还有旧匹配的情绪，下次同步不能又把它带回来 */
    @Test
    fun `the mood of a cleared match does not come back`() = runTest {
        val phone = device("phone")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        val old = record(InsightSource.Netease, MusicMood.Sad, subject = "7")
        phone.insights.save(key, old)
        for (askedBefore in listOf(true, false)) {
            val tablet = device("tablet")
            if (askedBefore) tablet.insights.save(key, old)
            tablet.insights.rematch(key, null, 2_000L)

            phone.sendTo(tablet)
            assertNull(tablet.insights.find(key, InsightSource.Netease)?.mood)

            tablet.insights.rematch(key, "7", 3_000L)
            phone.sendTo(tablet)
            assertEquals(old.mood, tablet.insights.find(key, InsightSource.Netease)?.mood)
        }
    }

    @Test
    fun `a song matched to something else keeps its own answer`() = runTest {
        val phone = device("phone")
        val tablet = device("tablet")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        phone.insights.save(key, record(InsightSource.Netease, MusicMood.Sad, subject = "7"))
        tablet.insights.save(key, record(InsightSource.Netease, null, subject = "99"))
        val before = tablet.row(key, InsightSource.Netease)

        phone.sendTo(tablet)

        assertEquals(before, tablet.row(key, InsightSource.Netease))
    }

    /** 新匹配和旧匹配的情绪可以一起同步过来；没问过这首歌的设备也不能把旧的当成现在的 */
    @Test
    fun `a device that never asked only takes the mood of the current match`() = runTest {
        val phone = device("phone")
        phone.listen(video("7"))
        val key = phone.tracks().single().identityKey
        val answer = record(InsightSource.Netease, MusicMood.Sad, subject = "7")
        phone.insights.save(key, answer)
        phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm))
        val places = listOf<(SyncSong) -> SyncData>(
            { SyncData(playlists = listOf(SyncPlaylist(songs = listOf(it)))) },
            { SyncData(favoritePlaylists = listOf(SyncFavoritePlaylist(songs = listOf(it)))) },
            { SyncData(recentPlays = listOf(SyncRecentPlay(song = it))) }
        )
        for (place in places) for (match in listOf("7", "9", null)) {
            val tablet = device("tablet")
            phone.sendTo(tablet, place(SyncSong.fromSongItem(video(match))))
            val expected = answer.mood.takeIf { match != "9" }
            assertEquals("$match", expected, tablet.insights.find(key, InsightSource.Netease)?.mood)
            assertEquals(MusicMood.Calm, tablet.insights.find(key, InsightSource.Local)?.mood?.value?.moods?.single()?.mood)
        }
    }

    @Test
    fun `deleted playlists do not say what a song is matched to`() = runTest {
        val phone = device("phone")
        phone.listen(video("9"))
        val key = phone.tracks().single().identityKey
        val answer = record(InsightSource.Netease, MusicMood.Sad, subject = "9")
        phone.insights.save(key, answer)
        val before = listOf(SyncSong.fromSongItem(video("7")))
        val library = SyncData(
            playlists = listOf(SyncPlaylist(songs = before, isDeleted = true)),
            favoritePlaylists = listOf(SyncFavoritePlaylist(songs = before, isDeleted = true))
        )
        val tablet = device("tablet")
        phone.sendTo(tablet, library)
        assertEquals(answer.mood, tablet.insights.find(key, InsightSource.Netease)?.mood)

        // 同一首歌在两个歌单里对应着不同的曲目，两边都算
        val both = library.copy(playlists = listOf(SyncPlaylist(songs = before + SyncSong.fromSongItem(video("9")))))
        val other = device("other")
        phone.sendTo(other, both)
        assertEquals(answer.mood, other.insights.find(key, InsightSource.Netease)?.mood)
    }

    @Test
    fun `a restored backup does not bring back the mood of an old match`() = runTest {
        val phone = device("phone")
        phone.listen(video("7"))
        val key = phone.tracks().single().identityKey
        val answer = record(InsightSource.Netease, MusicMood.Sad, subject = "7")
        phone.insights.save(key, answer)
        for (match in listOf("7", "9")) {
            val restored = device("restored")
            val matches = TrackMatches.of(listOf(LocalPlaylist(1, "Mine", mutableListOf(video(match)))))
            datasets.newOrderedSink().use { sink ->
                phone.stats.captureSyncSnapshot(sink)
                sink.seal().use { restored.stats.applyMergedStats(it, 0, matches = matches) }
            }
            assertEquals(answer.mood.takeIf { match == "7" }, restored.insights.find(key, InsightSource.Netease)?.mood)
        }
    }

    /** 上次截取的统计会留着复用，情绪变了就不能再用它 */
    @Test
    fun `only a changed mood makes the last capture stale`() = runTest {
        val phone = device("phone")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        val start = phone.store.readConfirmedCaptureStamp()
        phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm))
        val changed = phone.store.readConfirmedCaptureStamp()
        assertNotEquals(start, changed)

        phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm).copy(audioMs = 180_000))
        phone.stats.applyMergedStats(phone.tracks(), 0)
        assertEquals(changed?.moodRevision, phone.store.readConfirmedCaptureStamp()?.moodRevision)

        phone.insights.save(key, record(InsightSource.Netease, null, subject = "7"))
        phone.insights.rematch(key, "8", 2_000L)
        assertEquals("there was no mood to lose", changed?.moodRevision, phone.store.readConfirmedCaptureStamp()?.moodRevision)

        phone.insights.save(key, record(InsightSource.Netease, MusicMood.Sad, subject = "8"))
        val matched = phone.store.readConfirmedCaptureStamp()?.moodRevision
        phone.insights.rematch(key, null, 3_000L)
        assertNotEquals(matched, phone.store.readConfirmedCaptureStamp()?.moodRevision)
        assertEquals(listOf("local"), phone.tracks().single().moods.map { it.source })
    }

    /** 情绪没记成时，已经写好的统计和后面的步骤照常 */
    @Test
    fun `a failure while learning is not passed on`() = runTest {
        val phone = device("phone")
        phone.listen(7)
        datasets.newOrderedSink().use { sink ->
            phone.stats.captureSyncSnapshot(sink)
            sink.seal().use { source ->
                phone.stats.learnMoods(object : SyncPlaybackSource by source {
                    override fun openTracks() = throw IOException("disk full")
                }, TrackMatches.None)
                val cancelled = CancellationException("stopped")
                val stopped = runCatching {
                    phone.stats.learnMoods(object : SyncPlaybackSource by source {
                        override fun openTracks() = throw cancelled
                    }, TrackMatches.None)
                }.exceptionOrNull()
                assertTrue(stopped is CancellationException)
            }
        }
    }

    @Test
    fun `a backup brings the moods back`() = runTest {
        val phone = device("phone")
        phone.listen(7)
        val track = phone.tracks().single()
        phone.insights.save(track.identityKey, record(InsightSource.Local, MusicMood.Calm))
        val text = StringWriter()
        JsonWriter(text).use { writer ->
            writer.beginObject()
            phone.stats.writeBackupStatistics(writer)
            writer.endObject()
        }
        assertTrue(text.toString(), "\"moods\":\"calm,1000\"" in text.toString())

        val restored = device("restored")
        restored.stats.applyMergedStats(phone.tracks(), 0)
        assertEquals(phone.tracks().single().moods, restored.tracks().single().moods)
        val paged = device("paged")
        datasets.newOrderedSink().use { sink ->
            phone.stats.captureSyncSnapshot(sink)
            sink.seal().use { paged.stats.applyMergedStats(it, 0) }
        }
        assertEquals(phone.tracks().single().moods, paged.tracks().single().moods)
    }

    /** 统计没恢复成，已有的收听记录就不能换上备份里的情绪 */
    @Test
    fun `a backup that could not be restored leaves the moods alone`() = runTest {
        val phone = device("phone")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm))
        val restored = device("restored")
        restored.listen(7)
        datasets.newOrderedSink().use { sink ->
            phone.stats.captureSyncSnapshot(sink)
            sink.seal().use { source ->
                val broken = object : SyncPlaybackSource by source {
                    override fun openBuckets(order: SyncPlaybackBucketOrder) = throw IOException("cut short")
                }
                assertTrue(runCatching { restored.stats.applyMergedStats(broken, 0) }.exceptionOrNull() is IOException)
            }
        }
        assertNull(restored.row(key, InsightSource.Local))
    }

    @Test
    fun `statistics are still handed over when the moods cannot be read`() = runTest {
        val phone = device("phone")
        phone.listen(7)
        val known = phone.tracks()
        val unreadable = TrackMoodExchange { throw IOException("damaged table") }
        assertEquals(known, unreadable.attach(known))
    }

    @Test fun aBackupWrittenBeforeMoodsExistedReadsAsHavingNone() {
        val old = Gson().fromJson("""{"identityKey":"a","id":1}""", SyncTrackStat::class.java)
        assertEquals(emptyList<SyncTrackMood>(), SyncTrackMoodPolicy.normalize(old.moods))
    }
}
