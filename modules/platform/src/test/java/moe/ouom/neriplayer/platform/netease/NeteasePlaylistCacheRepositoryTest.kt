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
            assertEquals("译名", repo.findSongs(listOf(7L), emptyList()).single().song.subtitle)
            assertEquals("译名", repo.findSongs(emptyList(), listOf("Song")).single().song.subtitle)
        } finally {
            database.close()
        }
    }

    /** 一首歌在几个歌单里就会找到几条，旧歌单里的副标题不能盖掉新的 */
    @Test
    fun theSubtitleComesFromTheLatestPlaylistThatHasOne() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        try {
            val repo = NeteasePlaylistCacheRepository(context, database)
            repo.save(playlist(42L, savedAtMs = 2_000L, 7L to "新译名", 8L to null, 9L to null))
            repo.save(playlist(43L, savedAtMs = 1_000L, 7L to "旧译名", 8L to "只有旧歌单写了", 9L to null))

            assertEquals(mapOf(7L to "新译名", 8L to "只有旧歌单写了"), repo.findSubtitles(listOf(7L, 8L, 9L)))
        } finally {
            database.close()
        }
    }

    private fun playlist(id: Long, savedAtMs: Long, vararg subtitles: Pair<Long, String?>) = CachedNeteasePlaylistDetail(
        id, CachedNeteasePlaylistHeader(id, "Mix $id", "", 0L, subtitles.size), "signature",
        subtitles.map { (song, subtitle) ->
            CachedNeteasePlaylistTrack(song, "Song $song", "Artist", "Album", 0L, 120L, null, "$song", subtitle = subtitle)
        },
        savedAtMs = savedAtMs
    )
}
