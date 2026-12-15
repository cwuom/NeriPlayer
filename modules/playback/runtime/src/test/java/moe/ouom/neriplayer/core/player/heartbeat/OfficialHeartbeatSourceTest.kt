package moe.ouom.neriplayer.core.player.heartbeat

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackCoordinator
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Answers
import org.mockito.Mockito.mock

class OfficialHeartbeatSourceTest {

    @Test
    fun `artist filter can reach five skips without opening the official circuit`() = runTest {
        val blocked = song(2, artist = "Counted")
        val entry = artistEntry("counted", count = 5)
        val fixture = Fixture(entries = listOf(entry), candidates = listOf(blocked))
        val coordinator = HeartbeatNextTrackCoordinator(fixture.source)

        repeat(5) { used ->
            fixture.entries = listOf(entry.copy(suppressUsed = used))
            val anchor = if (used < 3) seed else song(3)
            val batch = coordinator.selectBatch(anchor, emptyList(), 30).songs
            assertTrue(batch.isEmpty())
            coordinator.onBatchAccepted(anchor, batch)
        }
        assertFalse(coordinator.isOfficialCircuitOpen())
        assertEquals(List(5) { Outcome(rejected = setOf(entry.revision)) }, fixture.outcomes)

        fixture.entries = listOf(entry.copy(suppressUsed = 5))
        assertEquals(listOf(blocked), coordinator.selectBatch(song(3), emptyList(), 30).songs)
    }

    @Test
    fun `accepting the empty batch spends the last skip without a release notice`() = runTest {
        val blocked = song(2)
        val entry = songEntry(blocked, count = 3, used = 2)
        val fixture = Fixture(entries = listOf(entry), candidates = listOf(blocked))

        val batch = fixture.source.selectBatch(seed, emptyList(), 30).songs
        assertTrue(batch.isEmpty())
        assertTrue(fixture.outcomes.isEmpty())

        fixture.source.onBatchAccepted(song(99), batch)
        assertTrue(fixture.outcomes.isEmpty())

        fixture.source.onBatchAccepted(seed, batch)
        fixture.source.onBatchAccepted(seed, batch)
        assertEquals(listOf(Outcome(rejected = setOf(entry.revision))), fixture.outcomes)
        assertTrue(fixture.notices.isEmpty())
    }

    @Test
    fun `accepting a batch before the skip limit only records the rejection`() = runTest {
        val blocked = song(2)
        val accepted = song(3)
        val entry = songEntry(blocked, count = 3, used = 1)
        val fixture = Fixture(entries = listOf(entry), candidates = listOf(blocked, accepted))

        val batch = fixture.source.selectBatch(seed, emptyList(), 30).songs
        fixture.source.onBatchAccepted(seed, batch)

        assertEquals(listOf(accepted), batch)
        assertEquals(listOf(Outcome(rejected = setOf(entry.revision))), fixture.outcomes)
        assertTrue(fixture.notices.isEmpty())
    }

    @Test
    fun `date only and legacy entries block without spending skips or announcing release`() = runTest {
        val dated = song(2)
        val legacy = song(3)
        val entries = listOf(
            songEntry(dated).copy(blockUntilMs = Long.MAX_VALUE),
            songEntry(legacy).copy(suppressUsed = 100),
        )
        val fixture = Fixture(entries = entries, candidates = listOf(dated, legacy))

        val batch = fixture.source.selectBatch(seed, emptyList(), 30).songs
        fixture.source.onBatchAccepted(seed, batch)

        assertTrue(batch.isEmpty())
        assertTrue(fixture.outcomes.all { it == Outcome() })
        assertTrue(fixture.notices.isEmpty())
    }

    @Test
    fun `permanent match wins and only counts an artist once across non queued candidates`() = runTest {
        val permanent = song(2, artist = "Overlap")
        val counted = song(3, artist = "Counted")
        val alsoCounted = song(4, artist = "Counted")
        val queued = song(5)
        val accepted = song(6)
        val overlap = artistEntry("overlap", count = 1)
        val countedEntry = artistEntry("counted", count = 2)
        val fixture = Fixture(
            entries = listOf(overlap, countedEntry, songEntry(queued, count = 1), songEntry(seed, count = 1),
                songEntry(permanent, count = 5).copy(permanent = true)),
            candidates = listOf(seed, queued, permanent, counted, accepted, alsoCounted),
        )

        val batch = fixture.source.selectBatch(seed, listOf(queued), 30).songs
        fixture.source.onBatchAccepted(seed, batch)

        assertEquals(listOf(accepted), batch)
        assertEquals(listOf(Outcome(rejected = setOf(countedEntry.revision))), fixture.outcomes)
    }

    @Test
    fun `first accepted exhausted song announces the recorded release and later batches stay quiet`() = runTest {
        val released = song(2)
        val entry = songEntry(released, count = 2, used = 2)
        val announced = entry.copy(suppressUsed = 3, exhaustedAtMs = 10L)
        val fixture = Fixture(entries = listOf(entry), candidates = listOf(released))
        fixture.recordedReleases = listOf(announced)

        val batch = fixture.source.selectBatch(seed, emptyList(), 30).songs
        assertEquals(listOf(released), batch)
        assertTrue(fixture.notices.isEmpty())
        fixture.source.onBatchAccepted(seed, batch)
        assertEquals(listOf(Outcome(released = setOf(entry.revision))), fixture.outcomes)
        assertEquals(listOf(released to announced), fixture.notices)

        fixture.entries = listOf(announced)
        fixture.recordedReleases = emptyList()
        fixture.source.onBatchAccepted(seed, fixture.source.selectBatch(seed, emptyList(), 30).songs)

        assertEquals(listOf(released to announced), fixture.notices)
        assertTrue(fixture.outcomes.drop(1).all { it == Outcome() })
    }

    @Test
    fun `artist release uses the first accepted matching song and excludes missing selections`() = runTest {
        val skipped = song(2, artist = "Artist")
        val accepted = song(3, artist = "Artist")
        val alsoAccepted = song(4, artist = "Artist")
        val notAccepted = song(5)
        val artist = artistEntry("artist", count = 2, used = 2)
        val omitted = songEntry(notAccepted, count = 1, used = 1)
        val announced = artist.copy(suppressUsed = 3)
        val fixture = Fixture(
            entries = listOf(artist, omitted),
            candidates = listOf(skipped, accepted, notAccepted, alsoAccepted),
        )
        fixture.recordedReleases = listOf(announced)

        val batch = fixture.source.selectBatch(seed, emptyList(), 30).songs
        assertEquals(listOf(skipped, accepted, notAccepted, alsoAccepted), batch)
        fixture.source.onBatchAccepted(seed, listOf(accepted, alsoAccepted))

        assertEquals(listOf(Outcome(released = setOf(artist.revision))), fixture.outcomes)
        assertEquals(listOf(accepted to announced), fixture.notices)
    }

    @Test
    fun `discarded pending batch is superseded by the next selection of the same anchor`() = runTest {
        val oldRejected = song(2)
        val newRejected = song(3)
        val oldEntry = songEntry(oldRejected, count = 1)
        val newEntry = songEntry(newRejected, count = 1)
        val fixture = Fixture(entries = listOf(oldEntry, newEntry), candidates = listOf(oldRejected))

        fixture.source.selectBatch(seed, emptyList(), 30)
        fixture.candidates = listOf(newRejected)
        fixture.source.onBatchAccepted(seed, fixture.source.selectBatch(seed, emptyList(), 30).songs)

        assertEquals(listOf(Outcome(rejected = setOf(newEntry.revision))), fixture.outcomes)
    }

    @Test
    fun `single track selection retries every blocking strategy at most twice without recording outcomes`() = runTest {
        val candidate = song(2)
        val entry = songEntry(candidate, count = 1)
        val fixture = Fixture()
        val blockingEntries = listOf(entry, entry.copy(permanent = true), songEntry(candidate),
            songEntry(candidate).copy(blockUntilMs = Long.MAX_VALUE))

        for (blockingEntry in blockingEntries) {
            fixture.entries = listOf(blockingEntry)
            fixture.nextSongs.addAll(List(3) { candidate })
            fixture.bypassCache.clear()

            assertNull(fixture.source.selectNext(seed, emptyList()))
            assertEquals(listOf(false, true, true), fixture.bypassCache)
        }
        assertTrue(fixture.outcomes.isEmpty())
        assertTrue(fixture.notices.isEmpty())
    }

    @Test
    fun `single track selection accepts an eligible retry without reporting release`() = runTest {
        val blocked = song(2)
        val exhausted = song(3)
        val fixture = Fixture(entries = listOf(songEntry(blocked), songEntry(exhausted, count = 1, used = 1)))
        fixture.nextSongs.addAll(listOf(blocked, exhausted))

        assertEquals(exhausted, fixture.source.selectNext(seed, emptyList()))
        assertEquals(listOf(false, true), fixture.bypassCache)
        assertTrue(fixture.outcomes.isEmpty())
        assertTrue(fixture.notices.isEmpty())
    }

    private data class Outcome(
        val rejected: Set<DislikeEntryRevision> = emptySet(),
        val released: Set<DislikeEntryRevision> = emptySet(),
    )

    private class Fixture(
        var entries: List<DislikeEntry> = emptyList(),
        var candidates: List<SongItem> = emptyList(),
    ) {
        val nextSongs = ArrayDeque<SongItem>()
        val bypassCache = mutableListOf<Boolean>()
        val outcomes = mutableListOf<Outcome>()
        val notices = mutableListOf<Pair<SongItem, DislikeEntry>>()
        var recordedReleases: List<DislikeEntry> = emptyList()

        private val platform = mock(NeteasePlaymodeIntelligenceRepository::class.java) { call ->
            when (call.method.name) {
                "isLoggedIn" -> true
                "fetchSongBatch" -> candidates.filter(call.getArgument<(SongItem) -> Boolean>(2))
                "fetchNextSong" -> {
                    bypassCache += call.getArgument<Boolean>(1)
                    nextSongs.removeFirstOrNull()
                }
                else -> Answers.RETURNS_DEFAULTS.answer(call)
            }
        }

        private val disliked = mock(DislikedSongRepository::class.java) { call ->
            when (call.method.name) {
                "snapshotEntries" -> entries
                "recordBatchOutcome" -> {
                    outcomes += Outcome(call.getArgument(0), call.getArgument(1))
                    recordedReleases
                }
                else -> Answers.RETURNS_DEFAULTS.answer(call)
            }
        }

        val source = OfficialHeartbeatSource(platform, disliked) { song, entry -> notices += song to entry }
    }

    private fun songEntry(song: SongItem, count: Int? = null, used: Int = 0) =
        DislikeEntry(HeartbeatSongIdentity.identityKey(song), DislikeKind.SONG, suppressCount = count, suppressUsed = used)

    private fun artistEntry(name: String, count: Int, used: Int = 0) =
        DislikeEntry("artist:$name", DislikeKind.ARTIST, suppressCount = count, suppressUsed = used)

    private fun song(id: Long, artist: String = "Artist $id") =
        SongItem(id, "Song $id", artist, "", 0L, 0L, null, channelId = "netease")

    private val seed = song(1)
}
