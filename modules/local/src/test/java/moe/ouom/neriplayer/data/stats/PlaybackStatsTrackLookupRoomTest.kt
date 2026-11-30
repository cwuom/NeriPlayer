package moe.ouom.neriplayer.data.stats

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.stats.PlaybackStatsRoomStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsSyncCounterSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackStatsTrackLookupRoomTest {
    @Test
    fun batchLookupReturnsStatsForKeysBeyondOneQueryChunk() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        try {
            val store = PlaybackStatsRoomStore(database)
            store.importLegacyAndPromote(emptyList(), emptyList(), PlaybackStatsSyncCounterSnapshot(), 0, 0)
            val repo = PlaybackStatsRepository(context, store, backgroundScope) { "device" }
            val first = SongItem(1, "First", "Artist", "Album", 0, 180_000, null)
            val second = SongItem(2, "Second", "Artist", "Album", 0, 200_000, null)
            repo.recordListenDeltaNow(first, 30_000, 1, false, "first-1", 1_000)
            repo.recordListenDeltaNow(first, 20_000, 1, false, "first-2", 2_000)
            repo.recordListenDeltaNow(second, 10_000, 1, false, "second-1", 3_000)
            val firstKey = first.toStatisticsMetadata().identityKey
            val secondKey = second.toStatisticsMetadata().identityKey
            // 真实歌曲放在第一批之后，验证分批查询不会漏掉后面的键
            val keys = (0 until 1_200).map { "missing-$it" } + firstKey + secondKey + firstKey

            val stats = repo.getStatsForTracks(keys)

            assertEquals(setOf(firstKey, secondKey), stats.keys)
            assertEquals(2, stats.getValue(firstKey).playCount)
            assertEquals(50_000L, stats.getValue(firstKey).totalListenMs)
            assertEquals(2_000L, stats.getValue(firstKey).lastPlayedAt)
            assertEquals(1, stats.getValue(secondKey).playCount)
            assertEquals(emptyMap<String, Any>(), repo.getStatsForTracks(emptyList()))
        } finally {
            database.close()
        }
    }
}
