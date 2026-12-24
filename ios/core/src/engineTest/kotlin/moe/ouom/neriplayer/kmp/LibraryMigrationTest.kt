package moe.ouom.neriplayer.kmp

import androidx.sqlite.execSQL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson

/** 第一次发布之前的试用版已经有人装过，升级不能丢歌单 */
class LibraryMigrationTest {
    @Test
    fun versionTwoLibrariesKeepPlaylistsAndHistory() = runTest {
        val path = temporaryDatabasePath()
        createSqliteDriver().open(path).let { connection ->
            Database.schemaForTest(2).forEach(connection::execSQL)
            songs(3).forEach { song ->
                val json = LenientJson.encodeToString(Song.serializer(), song).replace("'", "''")
                connection.execSQL("INSERT INTO songs VALUES ('${song.key}', 'NETEASE', '${song.title}', '歌手', '', '$json')")
            }
            connection.execSQL("INSERT INTO playlists VALUES (1, '喜欢', 0, 500, 500, 1), (2, '跑步', 1, 900, 900, 0), (5, '睡前', 2, 700, 700, 0)")
            connection.execSQL("INSERT INTO playlist_items VALUES (1, 'netease:1', 0, 10), (2, 'netease:2', 0, 20), (2, 'netease:1', 1, 30), (5, 'netease:3', 0, 40)")
            connection.execSQL("INSERT INTO history VALUES ('netease:2', 1000, 4), ('netease:3', 2000, 1)")
            connection.execSQL("INSERT INTO listening VALUES (20000, 'netease:1', 60000, 1)")
            connection.execSQL("PRAGMA user_version = 2")
            connection.close()
        }
        val store = LibraryStore(LibraryContext(Database(path, createSqliteDriver(), createDatabaseDispatcher())) { 5_000 })
        store.ensureFavorites()
        val playlists = store.playlists()
        assertEquals(listOf(Database.FAVORITES_ID, 902L, 905L, Database.LOCAL_FILES_ID), playlists.map { it.id })
        assertEquals(listOf("1"), store.playlistSongs(Database.FAVORITES_ID).map { it.id })
        assertEquals(listOf("2", "1"), store.playlistSongs(902).map { it.id })
        assertEquals(listOf("3"), store.playlistSongs(905).map { it.id })
        assertEquals(listOf("3", "2"), store.recentlyPlayed(5).map { it.song.id })
        assertTrue(store.createPlaylist("新的") > 905)
    }
}
