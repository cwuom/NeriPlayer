package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.LocalFile
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 一个位置上先后放过几首歌时，歌单和历史里的各自还是原来那首 */
class LocalFilePlacesTest {
    private var clock = 1_000L
    private val database = Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())
    private val store = LibraryStore(LibraryContext(database) { clock++ })

    /** 大小和时长一样的才是同一个文件，所以用 [size] 分开 */
    private fun file(path: String, title: String, size: Long) =
        LocalFile(song("hash-$path", platform = Platform.LOCAL).copy(title = title, relativePath = path, durationMs = size * 1000), path, size, 1)

    private suspend fun titles(list: Long) = store.playlistSongs(list).map { it.title }

    private suspend fun hidden(title: String, size: Long): Song {
        store.syncLocalFiles(listOf(file("a.mp3", title, size)), setOf("a.mp3"))
        return store.localSongs().single().also { store.hideLocalSongs(listOf(it.key)) }
    }

    /** 甲移走以后，它的位置上放了乙，乙也移走了。那个位置上现在是乙，放回来的也要是乙 */
    @Test
    fun theLastSongAtAPlaceIsTheOneToBringBack() = runTest {
        for (isSavedBefore in listOf(false, true)) {
            val first = hidden("甲", 10)
            val second = hidden("乙", 20)
            store.setFavorite(second, true)
            // 上一个测试版存下的，两首都写着这个位置
            if (isSavedBefore) database.transaction {
                execute("UPDATE songs SET payload = json_set(payload, '$.relativePath', 'a.mp3') WHERE song_key = ?", first.key)
            }
            store.restoreHiddenFiles()
            assertEquals(listOf(second.key), store.localSongs().map { it.key })
            assertNull(store.localPath(first.key))
            store.syncLocalFiles(emptyList(), emptySet())
            store.removeOrphans()
        }
    }

    /** 甲挪走了还没读出来，原来的位置上来了乙：甲移走过的，新来一首就是；没移走的，要认得出是从别处挪来的。甲在歌单和历史里的位置要留到读出来 */
    @Test
    fun aMovedSongWhosePlaceWasTakenIsNotForgotten() = runTest {
        for (isHidden in listOf(false, true)) {
            store.syncLocalFiles(listOf(file("a.mp3", "甲", 10)), setOf("a.mp3"))
            val song = store.localSongs().single()
            if (!isHidden) store.syncLocalFiles(listOf(file("b.mp3", "乙", 20)), setOf("a.mp3", "b.mp3"))
            val list = store.createPlaylist("歌单$isHidden")
            store.addToPlaylist(list, listOf(song))
            store.recordPlay(song)
            if (isHidden) store.hideLocalSongs(listOf(song.key))

            store.syncLocalFiles(listOf(file("a.mp3", "乙", 20)), setOf("a.mp3", "新/甲.mp3"), setOf(10L))
            assertEquals(listOf("甲"), titles(list))
            assertEquals(listOf("乙"), store.localSongs().map { it.title })
            assertNull(store.playlistSongs(list).single().relativePath, "不能照着旧位置放成乙")
            // 又扫了一遍还是读不出来
            store.syncLocalFiles(emptyList(), setOf("a.mp3", "新/甲.mp3"), setOf(10L))
            assertEquals(listOf("甲"), titles(list))

            store.syncLocalFiles(listOf(file("新/甲.mp3", "甲", 10)), setOf("a.mp3", "新/甲.mp3"))
            assertEquals("新/甲.mp3", store.localPath(song.key))
            assertEquals(listOf("新/甲.mp3"), store.playlistSongs(list).map { it.relativePath })
            assertTrue(store.recentlyPlayed(5).any { it.song.key == song.key })
            store.syncLocalFiles(emptyList(), emptySet())
            assertTrue(store.recentlyPlayed(5).isEmpty())
        }
    }

    /** 甲挪走了还没读出来，乙是第一次见到、就放在甲原来的位置上：不能当成甲改过标签 */
    @Test
    fun aNewFileAtTheOldPlaceIsNotTakenForTheMovedSong() = runTest {
        store.syncLocalFiles(listOf(file("a.mp3", "甲", 10)), setOf("a.mp3"))
        val song = store.localSongs().single()
        val list = store.createPlaylist("跑步")
        store.addToPlaylist(list, listOf(song))
        store.syncLocalFiles(listOf(file("a.mp3", "乙", 20)), setOf("a.mp3", "b.mp3"), setOf(10L))
        assertEquals(listOf("甲"), titles(list))
        assertTrue(store.localSongs().single().key != song.key)
        store.syncLocalFiles(listOf(file("b.mp3", "甲", 10)), setOf("a.mp3", "b.mp3"))
        assertEquals("b.mp3", store.localPath(song.key))
        // 没有别的文件可等时，换了内容还是改过标签的那首
        store.syncLocalFiles(listOf(file("b.mp3", "甲", 11)), setOf("a.mp3", "b.mp3"))
        assertEquals("b.mp3", store.localPath(song.key))
    }

    /** 队列里的甲记着旧位置，那里后来是乙，乙又从列表里移走了、文件还在 */
    @Test
    fun aPlaceTakenByAHiddenSongIsNotPlayedAsTheOldOne() = runTest {
        val gone = song("gone", platform = Platform.LOCAL).copy(relativePath = "a.mp3")
        val taken = hidden("乙", 20)
        assertNull(store.leftoverPath(gone))
        assertEquals("a.mp3", store.leftoverPath(taken))
    }

    /** 等着读出来的歌没有位置可放，队列里记着的旧位置已经是别的歌。等的文件没了，别的都没变也要再对一遍 */
    @Test
    fun aWaitingSongIsNotPlayedFromItsOldPlace() = runTest {
        store.syncLocalFiles(listOf(file("a.mp3", "甲", 10)), setOf("a.mp3"))
        val song = store.localSongs().single()
        assertEquals("b.mp3", store.leftoverPath(song.copy(id = "没登记的", relativePath = "b.mp3")))
        assertNull(store.leftoverPath(song.copy(id = "没登记的")), "已经是甲的了")
        val list = store.createPlaylist("跑步")
        store.addToPlaylist(list, listOf(song))
        assertFalse(store.hasSettledFiles(emptySet()))
        store.hideLocalSongs(listOf(song.key))
        store.syncLocalFiles(listOf(file("a.mp3", "乙", 20)), setOf("a.mp3", "b.mp3"), setOf(10L))
        assertNull(store.leftoverPath(song))
        assertNull(store.leftoverPath(song.copy(relativePath = "c.mp3")))
        for (unread in listOf(setOf(10L), setOf(0L), setOf(10L, 30L))) assertFalse(store.hasSettledFiles(unread), "$unread")
        for (unread in listOf(emptySet(), setOf(30L))) assertTrue(store.hasSettledFiles(unread), "$unread")
        store.syncLocalFiles(emptyList(), setOf("a.mp3"))
        assertTrue(titles(list).isEmpty())
        assertFalse(store.hasSettledFiles(emptySet()))
    }

    /** 等的那个文件原来是别的歌，或者已经不在了，就不再留着 */
    @Test
    fun aSongThatNeverComesBackIsCleared() = runTest {
        store.syncLocalFiles(listOf(file("a.mp3", "甲", 10)), setOf("a.mp3"))
        val song = store.localSongs().single()
        val list = store.createPlaylist("跑步")
        store.addToPlaylist(list, listOf(song))
        store.hideLocalSongs(listOf(song.key))
        store.syncLocalFiles(listOf(file("a.mp3", "乙", 20)), setOf("a.mp3", "b.mp3"), setOf(10L))
        assertEquals(listOf("甲"), titles(list))
        store.syncLocalFiles(emptyList(), setOf("a.mp3"))
        assertTrue(titles(list).isEmpty())
        assertEquals(listOf("乙"), store.localSongs().map { it.title })
    }
}
