package moe.ouom.neriplayer.data.local.database.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRecord
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheTrackRecord
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformPlaylistCacheDaoTest {
    @Test
    fun `a song in several cached playlists is found once, in the one opened last`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        try {
            val store = PlatformPlaylistCacheRoomStore(database)
            store.replace(playlist("old", savedAt = 100L, 1L to "纸船", 2L to "灯塔"))
            store.replace(playlist("new", savedAt = 300L, 3L to "Kite", 1L to "纸船"))
            store.replace(playlist("middle", savedAt = 200L, 1L to "纸船"))
            store.replace(playlist("radar", savedAt = 400L, 1L to "纸船", 9L to "别人的推荐").copy(signatureSecondary = "account"))
            store.replace(playlist("video", savedAt = 500L, 1L to "纸船").copy(platform = "bili_favorite"))

            suspend fun find(ids: List<Long>, names: List<String>) =
                store.findTracks("netease", ids, names).map { (track, playlist) -> Triple(track.itemId, track.name, playlist) }

            assertEquals(
                listOf(Triple(1L, "纸船", "new"), Triple(2L, "灯塔", "old")),
                find(listOf(1L, 2L, 9L), emptyList())
            )
            assertEquals(listOf(Triple(1L, "纸船", "new")), find(emptyList(), listOf("纸船", "别人的推荐")))
            assertEquals(listOf(Triple(3L, "Kite", "new")), find(emptyList(), listOf("KITE")))
            assertEquals(emptyList<Any>(), find(emptyList(), emptyList()))
        } finally {
            database.close()
        }
    }

    private fun playlist(title: String, savedAt: Long, vararg songs: Pair<Long, String>) = PlatformPlaylistCacheRecord(
        platform = "netease", cacheKey = title, title = title, savedAtMs = savedAt,
        tracks = songs.map { (id, name) -> PlatformPlaylistCacheTrackRecord(itemId = id, name = name, artist = "某人") }
    )
}
