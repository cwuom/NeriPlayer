package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.kmp.app.PlaylistOrganizer
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.HiddenFile
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.LocalFile
import moe.ouom.neriplayer.kmp.library.PlaylistAction
import moe.ouom.neriplayer.kmp.library.PlaylistHistory
import moe.ouom.neriplayer.kmp.library.SongFacts
import moe.ouom.neriplayer.kmp.library.compareNaturally
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.sortSongs
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.ListeningSession

class PlaylistSortingTest {
    private var clock = 1_790_000_000_000L
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { clock++ }
    private val store = LibraryStore(context)
    private val organizer = PlaylistOrganizer(store)

    private fun sorted(songs: List<Song>, field: LocalPlaylistSortField, descending: Boolean = false, facts: Map<String, SongFacts> = emptyMap()) =
        sortSongs(songs, LocalPlaylistSortOrder(field, descending), facts).map { it.id }

    private fun titled(id: String, title: String, artist: String = "", album: String = "", durationMs: Long = 0, position: Int = 0) =
        song(id).copy(title = title, artist = artist, album = album, durationMs = durationMs, albumPosition = position)

    @Test
    fun albumTracksFollowDiscAndTrackNumbers() {
        val songs = listOf(
            titled("1", "c", album = "B", position = 1002), titled("2", "b", album = "A", position = 2001),
            titled("3", "a", album = "A", position = 1010), titled("4", "d"), titled("5", "e", album = "B", position = 1001)
        )
        assertEquals(listOf("3", "2", "5", "1", "4"), sorted(songs, LocalPlaylistSortField.TRACK_NUMBER))
    }

    @Test
    fun missingValuesStayLastButNeverPlayedCountsAsZero() {
        val songs = listOf(titled("1", "a", durationMs = 300), titled("2", "b"), titled("3", "c", durationMs = 100))
        assertEquals(listOf("3", "1", "2"), sorted(songs, LocalPlaylistSortField.DURATION))
        assertEquals(listOf("1", "3", "2"), sorted(songs, LocalPlaylistSortField.DURATION, descending = true))
        val facts = mapOf("netease:1" to SongFacts(playCount = 2), "netease:3" to SongFacts(playCount = 9))
        assertEquals(listOf("3", "1", "2"), sorted(songs, LocalPlaylistSortField.PLAY_COUNT, descending = true, facts))
        assertEquals(listOf("2", "1", "3"), sorted(songs, LocalPlaylistSortField.PLAY_COUNT, facts = facts))
    }

    @Test
    fun fileNumbersCompareByValue() {
        assertEquals(listOf("1.mp3", "2.mp3", "02a.mp3", "10.mp3", "A.mp3", "b.mp3"), listOf("10.mp3", "b.mp3", "2.mp3", "A.mp3", "02a.mp3", "1.mp3").sortedWith(::compareNaturally))
    }

    @Test
    fun theChosenOrderIsRememberedAndOnlySavedOnRequest() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, listOf(titled("1", "b"), titled("2", "c"), titled("3", "a")))
        organizer.setOrder(id, LocalPlaylistSortField.TITLE, descending = false)
        assertEquals(LocalPlaylistSortField.TITLE, organizer.order(id).field)
        assertEquals(listOf("3", "1", "2"), organizer.songs(id).map { it.id })
        assertEquals(listOf("1", "2", "3"), store.playlistSongs(id).map { it.id })
        organizer.keepOrder(id)
        assertEquals(LocalPlaylistSortOrder.Default, organizer.order(id))
        assertEquals(listOf("3", "1", "2"), store.playlistSongs(id).map { it.id })
        assertEquals(PlaylistAction.APPLY_SORT, PlaylistHistory(context).list(id).first().action)
    }

    @Test
    fun addedDatesSurviveManualSortingAndPlaysAreCounted() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(1))
        clock += 1_000
        store.addToPlaylist(id, songs(3).drop(1))
        store.reorderPlaylist(id, listOf("netease:1", "netease:3", "netease:2"))
        organizer.setOrder(id, LocalPlaylistSortField.DATE_ADDED, descending = true)
        assertEquals(listOf("2", "3", "1"), organizer.songs(id).map { it.id })
        ListeningStore(context).record(songs(3).last(), 40_000, ListeningSession(playlistId = id))
        organizer.setOrder(id, LocalPlaylistSortField.LAST_PLAYED, descending = true)
        assertEquals("3", organizer.songs(id).first().id)
        organizer.setOrder(id, LocalPlaylistSortField.LISTEN_TIME, descending = false)
        assertEquals("3", organizer.songs(id).last().id)
    }

    @Test
    fun songsCanBeMovedToAPosition() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(6))
        organizer.move(id, listOf("netease:5", "netease:1"), position = 3)
        assertEquals(listOf("2", "3", "1", "5", "4", "6"), store.playlistSongs(id).map { it.id })
        organizer.move(id, listOf("netease:2"), position = 99)
        assertEquals("2", store.playlistSongs(id).last().id)
        assertEquals(PlaylistAction.INSERT, PlaylistHistory(context).list(id).first().action)
    }

    @Test
    fun aTextFileCanSetTheOrder() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, listOf(titled("1", "晴天", "周杰伦"), titled("2", "Yellow", "Coldplay"), titled("3", "稻香", "周杰伦")))
        val preview = organizer.previewOrder(id, "# 顺序\n1. 稻香 - 周杰伦\n2. yellow\n没有这首")
        assertEquals(listOf("3", "2", "1"), preview.songs.map { it.id })
        assertEquals(2 to listOf("没有这首"), preview.matched to preview.unmatched)
        organizer.applyOrder(id, preview)
        assertEquals(listOf("3", "2", "1"), store.playlistSongs(id).map { it.id })
        store.removeFromPlaylist(id, listOf("netease:2"))
        assertFailsWith<NeriException> { organizer.applyOrder(id, preview) }
        assertTrue(organizer.previewOrder(id, "1\n".repeat(20_001)).isTooLong)
    }

    @Test
    fun hiddenFilesStayHiddenUntilRestored() = runTest {
        val files = listOf("a.mp3", "b.mp3").map { path ->
            LocalFile(song(path).copy(platform = Platform.LOCAL, relativePath = path), path, sizeBytes = 10, modifiedAt = 20)
        }
        val paths = files.map { it.relativePath }.toSet()
        store.syncLocalFiles(files, paths)
        val hidden = store.hideLocalSongs(listOf(files[0].song.key))
        store.unhideLocalSongs(hidden)
        assertEquals(2 to 0, store.localSongs().size to store.hiddenFileCount(), "撤销后和没移走过一样")
        store.hideLocalSongs(listOf(files[0].song.key))
        assertEquals(listOf("b.mp3"), store.localSongs().map { it.id })
        assertEquals(paths, store.localFileStamps().keys, "扫描要当作没变过，不再读一遍")
        store.syncLocalFiles(emptyList(), paths)
        assertEquals(1 to 1, store.localSongs().size to store.hiddenFileCount())
        store.syncLocalFiles(files.map { it.copy(modifiedAt = 30) }, paths)
        assertEquals(1 to 1, store.localSongs().size to store.hiddenFileCount(), "扫描途中移走的，扫完不能又放回来")
        assertEquals("10:30", store.localFileStamps()["a.mp3"])
        store.restoreHiddenFiles()
        assertEquals(2 to 0, store.localSongs().size to store.hiddenFileCount())
        assertEquals("10:0", store.localFileStamps()["a.mp3"], "下次扫描要重新读一遍标签")
    }

    @Test
    fun hiddenFilesThatDisappearLeaveNothingBehind() = runTest {
        val files = listOf("a.mp3", "b.mp3", "c.mp3").mapIndexed { index, path ->
            LocalFile(song(path).copy(platform = Platform.LOCAL, relativePath = path, durationMs = 1_000L + index), path, sizeBytes = 10L + index, modifiedAt = 20)
        }
        store.syncLocalFiles(files, files.map { it.relativePath }.toSet())
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, files.map { it.song })
        store.setFavorite(files[0].song, true)
        files.forEach { store.recordPlay(it.song) }
        store.hideLocalSongs(files.take(2).map { it.song.key })
        // a 被删掉，b 只是挪了位置
        val moved = files[1].copy(song = files[1].song.copy(id = "x/b.mp3", relativePath = "x/b.mp3"), relativePath = "x/b.mp3")
        store.syncLocalFiles(listOf(moved), setOf("x/b.mp3", "c.mp3"))
        assertEquals(listOf("b.mp3", "c.mp3"), store.playlistSongs(id).map { it.id }.sorted())
        assertEquals("x/b.mp3", store.playlistSongs(id).first { it.id == "b.mp3" }.relativePath)
        assertEquals(listOf("b.mp3", "c.mp3"), store.recentlyPlayed(10).map { it.song.id }.sorted())
        assertEquals(emptyList(), store.playlistSongs(Database.FAVORITES_ID).map { it.id })
        assertEquals(0, store.hiddenFileCount())
        assertEquals(setOf("x/b.mp3", "c.mp3"), store.localFileStamps().keys)
        // 恢复以后还是原来那首，这时再删掉文件，歌单里也不会剩下
        store.hideLocalSongs(listOf(files[1].song.key))
        assertEquals(HiddenFile("x/b.mp3", "11:20"), store.hiddenFile(files[1].song.key), "旧队列里记的还是原来的位置")
        assertNull(store.hiddenFile(files[2].song.key))
        store.restoreHiddenFiles()
        store.syncLocalFiles(emptyList(), setOf("c.mp3"))
        assertEquals(listOf("c.mp3"), store.playlistSongs(id).map { it.id })
    }
}
