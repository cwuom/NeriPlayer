package moe.ouom.neriplayer.core.player.queue.heartbeat

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartbeatBatchSelectionTest {

    private val current = song(1)

    @Test
    fun `official batch is returned as is`() = runTest {
        val coordinator = HeartbeatNextTrackCoordinator(officialSource = BatchSelector(listOf(song(2), song(3))))

        assertEquals(listOf(song(2), song(3)), coordinator.selectBatch(current, emptyList(), 30).songs)
    }

    @Test
    fun `empty official batch yields nothing`() = runTest {
        val coordinator = HeartbeatNextTrackCoordinator(officialSource = BatchSelector(emptyList()))

        assertEquals(emptyList<SongItem>(), coordinator.selectBatch(current, emptyList(), 30).songs)
    }

    @Test
    fun `coordinator forwards acceptance after selection including an empty batch`() = runTest {
        val official = BatchSelector(emptyList())
        val coordinator = HeartbeatNextTrackCoordinator(officialSource = official)

        val batch = coordinator.selectBatch(current, emptyList(), 30).songs
        assertEquals(emptyList<Pair<SongItem, List<SongItem>>>(), official.acceptances)

        coordinator.onBatchAccepted(current, batch)
        assertEquals(listOf(current to batch), official.acceptances)
    }

    @Test
    fun `an empty batch produced by an open circuit never confirms the discarded official batch`() = runTest {
        val official = BatchSelector(emptyList())
        val coordinator = HeartbeatNextTrackCoordinator(officialSource = official)

        repeat(HeartbeatNextTrackCoordinator.MAX_CONSECUTIVE_FAILURES) {
            coordinator.selectBatch(current, emptyList(), 30)
        }
        assertTrue(coordinator.isOfficialCircuitOpen())
        coordinator.onBatchAccepted(current, coordinator.selectBatch(current, emptyList(), 30).songs)

        assertTrue(official.acceptances.isEmpty())
    }

    @Test
    fun `default batch stops when the selector keeps returning the same song`() = runTest {
        val selector = object : HeartbeatNextTrackSelector {
            override suspend fun selectNext(currentSong: SongItem, currentQueue: List<SongItem>) = song(2)
        }

        assertEquals(listOf(song(2)), selector.selectBatch(current, emptyList(), 30).songs)
    }

    private class BatchSelector(private val batch: List<SongItem>) : HeartbeatNextTrackSelector {
        val acceptances = mutableListOf<Pair<SongItem, List<SongItem>>>()

        override suspend fun selectNext(currentSong: SongItem, currentQueue: List<SongItem>): SongItem? =
            batch.firstOrNull()

        override suspend fun selectBatch(
            currentSong: SongItem,
            currentQueue: List<SongItem>,
            limit: Int,
        ): HeartbeatBatchSelection {
            return HeartbeatBatchSelection(batch.take(limit))
        }

        override suspend fun onBatchAccepted(currentSong: SongItem, accepted: List<SongItem>) {
            acceptances += currentSong to accepted
        }
    }

    private fun song(id: Long) = SongItem(
        id = id,
        name = "song$id",
        artist = "歌手$id",
        album = "专辑$id",
        albumId = id,
        durationMs = 180_000L,
        coverUrl = null,
        channelId = "netease",
        sourceStableKey = "netease:$id",
    )
}
