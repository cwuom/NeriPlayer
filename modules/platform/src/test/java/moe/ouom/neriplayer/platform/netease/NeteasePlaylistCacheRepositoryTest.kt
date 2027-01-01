package moe.ouom.neriplayer.platform.netease

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NeteasePlaylistCacheRepositoryTest {
    @Test
    fun lyricSearchKeepsSubtitlesForCachedSongsFoundByIdOrName() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        try {
            val repo = NeteasePlaylistCacheRepository(context, database)
            val song = CachedNeteasePlaylistTrack(7L, "Song", "Artist", "Album", 0L, 120L, null, "7", subtitle = "译名")
            repo.save(
                CachedNeteasePlaylistDetail(
                    42L, CachedNeteasePlaylistHeader(42L, "Mix", "", 0L, 1), "signature", listOf(song)
                )
            )
            assertEquals("译名", repo.findSongs(listOf(7L), emptyList()).single().first.subtitle)
            assertEquals("译名", repo.findSongs(emptyList(), listOf("Song")).single().first.subtitle)
        } finally {
            database.close()
        }
    }
}
