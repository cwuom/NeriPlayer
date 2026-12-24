package moe.ouom.neriplayer.data.stats.insight

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import com.google.gson.stream.JsonWriter
import java.io.StringWriter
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
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsSyncCounterSnapshot
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.merge.stats.SyncTrackMoodPolicy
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

    private suspend fun Device.listen(id: Long) = stats.recordListenDeltaNow(
        SongItem(id, "Song $id", "Artist", "Netease - Album", 0, 180_000, null), 60_000, 1,
        scheduleSync = false, eventId = "event-$id", playedAt = 1_704_153_600_000L + id, playedZone = "UTC"
    )

    private suspend fun Device.tracks(): List<SyncTrackStat> = datasets.newOrderedSink().use { sink ->
        stats.captureSyncSnapshot(sink)
        sink.seal().use { source -> source.openTracks().use { it.nextPage() } }
    }

    private suspend fun Device.sendTo(other: Device) = datasets.newOrderedSink().use { sink ->
        val captured = stats.captureSyncSnapshot(sink)
        sink.seal().use { source ->
            val revision = checkNotNull(other.store.readPrimaryState()).revision
            assertTrue(other.stats.applySyncSnapshot(source, captured.clearedAt, revision))
        }
    }

    private fun record(
        source: InsightSource, mood: MusicMood?, chorus: InsightAnswer<TrackChorus>? = null, subject: String? = null, revision: Int = source.revision
    ) = TrackInsightRecord(
        source, chorus, InsightAnswer(mood?.let { TrackMood(listOf(MoodShare(it, 1f)), listOf("流行"), 96, source) }), subject, revision = revision, updatedAt = 1_000L
    )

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
        val phone = device("phone")
        val tablet = device("tablet")
        phone.listen(7)
        val key = phone.tracks().single().identityKey
        val chorus = InsightAnswer(TrackChorus(ChorusSpan(50_000, 70_000), source = InsightSource.Local))
        tablet.insights.save(key, record(InsightSource.Local, MusicMood.Happy, chorus, revision = 5))
        val before = checkNotNull(tablet.row(key, InsightSource.Local))
        phone.insights.save(key, record(InsightSource.Local, MusicMood.Calm))

        phone.sendTo(tablet)

        val wanted = checkNotNull(phone.row(key, InsightSource.Local))
        assertEquals(before.copy(moods = wanted.moods, revision = wanted.revision), tablet.row(key, InsightSource.Local))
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

        phone.insights.forget(key, InsightSource.Local)
        assertNotEquals(changed?.moodRevision, phone.store.readConfirmedCaptureStamp()?.moodRevision)
        assertTrue(phone.tracks().single().moods.isEmpty())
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
    }

    @Test fun aBackupWrittenBeforeMoodsExistedReadsAsHavingNone() {
        val old = Gson().fromJson("""{"identityKey":"a","id":1}""", SyncTrackStat::class.java)
        assertEquals(emptyList<SyncTrackMood>(), SyncTrackMoodPolicy.normalize(old.moods))
    }
}
