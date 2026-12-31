package moe.ouom.neriplayer.kmp

import androidx.sqlite.execSQL
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.LibraryBackup
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.LibrarySync
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.dislikeBook
import moe.ouom.neriplayer.kmp.model.Platform

/** 从上一个正式版升级，歌单、收藏、历史、改过的歌名一样都不能少 */
class ReleaseLibraryTest {
    private var time = 1_790_000_100_000L
    private val video = song("BV1GJ411x7h7", platform = Platform.BILIBILI).copy(durationMs = 200_000)

    private fun open(path: String) = LibraryContext(Database(path, createSqliteDriver(), createDatabaseDispatcher())) { time++ }

    private fun releaseLibrary(): LibraryContext {
        val path = temporaryDatabasePath()
        createSqliteDriver().open(path).apply {
            RELEASE_LIBRARY.lines().forEach(::execSQL)
            close()
        }
        return open(path)
    }

    private suspend fun assertComplete(context: LibraryContext) {
        val store = LibraryStore(context)
        val lists = store.playlists().associateBy { it.name }
        assertEquals(listOf(video.copy(partId = 8).key, video.key, "netease:1"), store.playlistSongs(FAVORITES_ID).map { it.key })
        val running = store.playlistSongs(lists.getValue("跑步").id)
        assertEquals(listOf("netease:1", "netease:2", "netease:3"), running.map { it.key }.filterNot { it.startsWith("local:") })
        assertEquals("改过的名字" to "改过的歌手", running.first().let { it.title to it.artist })
        val edit = SongEditStore(context).edit("netease:1")
        assertEquals(listOf("改过的名字", "改过的歌手", "[00:01.00]词", 300L), listOf(edit?.title, edit?.artist, edit?.lyric, edit?.lyricOffsetMs))
        assertEquals(listOf("netease:2", video.key, "netease:1"), store.recentlyPlayed(9).map { it.song.key })
        assertEquals(5_000L, store.rememberedPosition(song("2")))
        assertEquals(60_000L, ListeningStore(context).report(null, 9).totalMs)
        assertEquals(listOf("叶惠美"), CollectionStore(context).saved().map { it.title })
        assertEquals(listOf("netease:9") to listOf("netease:8"), context.database.use { dislikeBook() }.let { book -> book.entries.map { it.key } to book.deletions.map { it.key } })
    }

    @Test
    fun theLibraryOpensWithEverythingInIt() = runTest {
        val context = releaseLibrary()
        assertComplete(context)
        val store = LibraryStore(context)
        assertEquals(mapOf("Track 01.mp3" to "10:1", "Track 02.mp3" to "10:1", "c.mp3" to "30:1"), store.localFileStamps())
        assertEquals(1, store.hiddenFileCount())
        // 扫描过后，移走的歌还在歌单里，两段录音还是两首
        store.syncLocalFiles(emptyList(), setOf("Track 01.mp3", "Track 02.mp3", "c.mp3"))
        assertEquals(5, store.playlistSongs(store.playlists().single { it.name == "跑步" }.id).size)
        assertEquals(2, store.localSongs().size)
        // 以前同一个视频能收藏两遍，取消时一起去掉
        store.setFavorite(video, false)
        assertEquals(setOf("netease:1"), store.favoriteKeys())
    }

    @Test
    fun theBackupRestoresEverything() = runTest {
        val file = File(temporaryDatabasePath() + ".json").apply { writeBytes(RELEASE_BACKUP.encodeToByteArray()) }
        val context = open(temporaryDatabasePath())
        LibraryStore(context).ensureFavorites()
        LibraryBackup(context, LibrarySync(context, SyncEngine.datasetStore("${file.path}-cache"), "平板")) { false }.restore(file.path)
        assertComplete(context)
    }
}
