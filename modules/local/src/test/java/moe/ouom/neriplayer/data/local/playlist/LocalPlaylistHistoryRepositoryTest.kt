package moe.ouom.neriplayer.data.local.playlist

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRecorder
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRevertStatus
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryStore
import moe.ouom.neriplayer.data.playlist.history.withLocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistHistoryRepositoryTest : LocalPlaylistRepositoryTestSupport() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDownScope() = scope.cancel()

    private class Fixture(
        val repository: LocalPlaylistRepository,
        val history: LocalPlaylistHistoryRecorder,
        val syncStore: LocalPlaylistSyncMutationStore
    ) {
        fun songIds(id: Long = PLAYLIST_ID) = repository.playlists.value.first { it.id == id }.songs.map { it.id }
        fun song(songId: Long) = repository.playlists.value.first { it.id == PLAYLIST_ID }.songs.single { it.id == songId }

        /** 模拟云同步之类不进操作记录的改动 */
        suspend fun changeSong(songId: Long, change: (SongItem) -> SongItem) = repository.updatePlaylists(
            repository.playlists.value.map { playlist ->
                playlist.copy(songs = playlist.songs.map { if (it.id == songId) change(it) else it }.toMutableList())
            }
        )
        suspend fun actions(): List<LocalPlaylistHistoryAction> {
            history.awaitIdle()
            return history.summaries.value.map { it.action }
        }
        suspend fun latestId(): Long {
            history.awaitIdle()
            return history.summaries.value.first().id
        }
    }

    /** 早期的记录里没有成员标识；返回那条记录的时间 */
    private fun forgetMarks(entryId: Long): Long {
        val store = LocalPlaylistHistoryStore(File(tempFolder.root, "history"))
        val recorded = requireNotNull(store.readEntry(entryId))
        val changes = recorded.changes.map { change -> change.copy(added = change.added.map { it.copy(tokens = null) }) }
        store.writeEntry(recorded.copy(changes = changes))
        return recorded.time
    }

    private suspend fun fixture(
        songCount: Int = 5,
        syncStore: LocalPlaylistSyncMutationStore = InMemoryLocalPlaylistSyncMutationStore()
    ): Fixture {
        val history = LocalPlaylistHistoryRecorder(LocalPlaylistHistoryStore(File(tempFolder.root, "history")), scope = scope)
        val repository = LocalPlaylistRepository.createForTest(
            context = mockContext(),
            file = File(tempFolder.root, "playlists.json"),
            syncMutationStore = syncStore,
            history = history
        )
        // 初始数据走非本地变更入口，不应进入记录
        repository.updatePlaylists(
            listOf(
                LocalPlaylist(
                    id = PLAYLIST_ID,
                    name = "Mix",
                    songs = (1..songCount).map(::localSong).toMutableList(),
                    songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
                )
            )
        )
        return Fixture(repository, history, syncStore)
    }

    @Test
    fun `local edits and cloud sync merges are recorded with their source`() = runBlocking {
        val f = fixture()
        assertEquals(emptyList<LocalPlaylistHistoryAction>(), f.actions())

        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(2)))
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(9)))
        f.repository.renamePlaylist(PLAYLIST_ID, "Road")
        f.repository.createPlaylist("Fresh")
        val version = f.syncStore.getSyncMutationVersion()
        val remote = f.repository.playlists.value.map { if (it.id == PLAYLIST_ID) it.copy(name = "Road Trip") else it }
        assertTrue(f.repository.applySyncedPlaylistsIfUnchanged(remote, version))
        // 不标记本地变更的后台整理（例如初始化导入）仍然不进记录
        f.repository.updatePlaylists(f.repository.playlists.value.map { it.copy(modifiedAt = it.modifiedAt + 1) })

        assertEquals(
            listOf(
                LocalPlaylistHistoryAction.RENAME,
                LocalPlaylistHistoryAction.CREATE,
                LocalPlaylistHistoryAction.RENAME,
                LocalPlaylistHistoryAction.ADD_SONGS,
                LocalPlaylistHistoryAction.REMOVE_SONGS
            ),
            f.actions()
        )
        assertEquals(listOf(true, false, false, false, false), f.history.summaries.value.map { it.fromSync })

        // 云同步带来的改名也能撤销
        f.repository.undoHistoryEntry(f.history.summaries.value.first().id)
        assertEquals("Road", f.repository.playlists.value.first { it.id == PLAYLIST_ID }.name)
    }

    @Test
    fun `undo restores removed songs in place and undoing the undo removes them again`() = runBlocking {
        val f = fixture()
        val original = f.songIds()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(2), localSong(4)))
        val removeId = f.latestId()

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(removeId).status)
        assertEquals(original, f.songIds())
        val undoEntry = f.history.summaries.value.first()
        assertEquals(LocalPlaylistHistoryAction.UNDO, undoEntry.action)
        assertEquals(undoEntry.id, f.history.summaries.value.first { it.id == removeId }.revertedBy)

        f.repository.undoHistoryEntry(undoEntry.id)
        assertEquals(original - setOf(2L, 4L), f.songIds())
    }

    @Test
    fun `consecutive drags merge into one entry and dragging back clears it`() = runBlocking {
        val f = fixture()
        val identities = { f.repository.playlists.value.single().songs.map { it.identity() } }
        val start = identities()
        f.repository.reorderSongs(PLAYLIST_ID, start.toMutableList().apply { add(0, removeAt(3)) })
        val afterFirst = identities()
        f.repository.reorderSongs(PLAYLIST_ID, afterFirst.toMutableList().apply { add(4, removeAt(1)) })
        assertEquals(listOf(LocalPlaylistHistoryAction.REORDER), f.actions())

        f.repository.reorderSongs(PLAYLIST_ID, start)
        assertEquals(emptyList<LocalPlaylistHistoryAction>(), f.actions())
    }

    @Test
    fun `labelled sort undo restores the custom order`() = runBlocking {
        val f = fixture(songCount = 30)
        val original = f.songIds()
        val current = f.repository.playlists.value.single().songs.map { it.identity() }
        withLocalPlaylistHistoryAction(LocalPlaylistHistoryAction.SHUFFLE) {
            f.repository.reorderSongs(PLAYLIST_ID, current.shuffled(kotlin.random.Random(7)), current)
        }
        assertEquals(listOf(LocalPlaylistHistoryAction.SHUFFLE), f.actions())
        f.repository.undoHistoryEntry(f.latestId())
        assertEquals(original, f.songIds())
    }

    @Test
    fun `deleted playlist comes back with its songs`() = runBlocking {
        val f = fixture()
        val original = f.songIds()
        f.repository.deletePlaylist(PLAYLIST_ID)
        assertNull(f.repository.playlists.value.firstOrNull { it.id == PLAYLIST_ID })

        f.repository.undoHistoryEntry(f.latestId())
        assertEquals(original, f.songIds())
        assertEquals("Mix", f.repository.playlists.value.single { it.id == PLAYLIST_ID }.name)
    }

    @Test
    fun `undo skips songs that were already changed later instead of failing`() = runBlocking {
        val f = fixture()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(8), localSong(9)))
        val addId = f.latestId()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(8)))

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(addId).status)
        assertEquals((1L..5L).toSet(), f.songIds().toSet())
        assertEquals(LocalPlaylistHistoryRevertStatus.NOTHING_TO_DO, f.repository.undoHistoryEntry(addId).status)
    }

    @Test
    fun `rollback undoes everything after a step and can itself be undone`() = runBlocking {
        val f = fixture()
        val original = f.songIds()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(1)))
        val firstStep = f.latestId()
        f.repository.renamePlaylist(PLAYLIST_ID, "Renamed")
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(7)))
        val edited = f.songIds()

        val result = f.repository.rollbackHistoryBefore(firstStep, PLAYLIST_ID)
        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, result.status)
        assertEquals(original, f.songIds())
        assertEquals("Mix", f.repository.playlists.value.single().name)
        val rollback = f.history.summaries.value.first()
        assertEquals(LocalPlaylistHistoryAction.ROLLBACK, rollback.action)
        assertEquals(3, rollback.revertOf.size)

        f.repository.undoHistoryEntry(rollback.id)
        assertEquals(edited.toSet(), f.songIds().toSet())
        assertEquals("Renamed", f.repository.playlists.value.single().name)
    }

    @Test
    fun `clearing one playlist keeps other playlists history and strips shared entries`() = runBlocking {
        val f = fixture()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(1)))
        f.repository.createPlaylist("Other")
        val otherId = f.repository.playlists.value.first { it.name == "Other" }.id
        f.repository.addPreparedSongsToPlaylist(otherId, listOf(localSong(8)))
        f.repository.deletePlaylistsWithResult(listOf(PLAYLIST_ID, otherId))
        f.history.awaitIdle()

        f.history.clear(PLAYLIST_ID)

        val remaining = f.history.summaries.value
        assertEquals(
            listOf(LocalPlaylistHistoryAction.DELETE, LocalPlaylistHistoryAction.ADD_SONGS, LocalPlaylistHistoryAction.CREATE),
            remaining.map { it.action }
        )
        assertTrue(remaining.none { PLAYLIST_ID in it.playlistIds })
        // 共享的批量删除只剩另一个歌单，撤销后只恢复它
        f.repository.undoHistoryEntry(remaining.first().id)
        assertEquals(listOf(otherId), f.repository.playlists.value.map { it.id })
    }

    @Test
    fun `rollback from one playlist leaves other playlists of a shared sync entry alone`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("Other")
        val otherId = f.repository.playlists.value.first { it.name == "Other" }.id
        f.repository.addPreparedSongsToPlaylist(otherId, listOf(localSong(8)))
        val version = f.syncStore.getSyncMutationVersion()
        val remote = f.repository.playlists.value.map { playlist ->
            when (playlist.id) {
                PLAYLIST_ID -> playlist.copy(songs = playlist.songs.drop(1).toMutableList())
                otherId -> playlist.copy(name = "Other Remote")
                else -> playlist
            }
        }
        assertTrue(f.repository.applySyncedPlaylistsIfUnchanged(remote, version))
        val syncId = f.latestId()

        f.repository.rollbackHistoryBefore(syncId, PLAYLIST_ID)

        assertEquals((1L..5L).toList(), f.songIds())
        assertEquals("Other Remote", f.repository.playlists.value.first { it.id == otherId }.name)
    }

    @Test
    fun `rollback before an undone then redone addition removes the song`() = runBlocking {
        val f = fixture()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(9)))
        val addId = f.latestId()
        f.repository.undoHistoryEntry(addId)
        f.repository.undoHistoryEntry(f.latestId())
        assertTrue(9L in f.songIds())
        f.repository.renamePlaylist(PLAYLIST_ID, "Later")

        f.repository.rollbackHistoryBefore(addId, PLAYLIST_ID)

        assertEquals((1L..5L).toSet(), f.songIds().toSet())
        assertEquals("Mix", f.repository.playlists.value.single().name)
    }

    @Test
    fun `undo of a removal combined with a reorder restores the exact original order`() = runBlocking {
        val f = fixture(songCount = 3)
        val version = f.syncStore.getSyncMutationVersion()
        val current = f.repository.playlists.value.single()
        // 同一次提交里删掉中间那首并把剩下两首调换顺序：[1,2,3] -> [3,1]
        val remote = current.copy(songs = mutableListOf(current.songs[2], current.songs[0]))
        assertTrue(f.repository.applySyncedPlaylistsIfUnchanged(listOf(remote), version))
        assertEquals(listOf(3L, 1L), f.songIds())

        val result = f.repository.undoHistoryEntry(f.latestId())

        assertEquals("$result", listOf(1L, 2L, 3L), f.songIds())
    }

    @Test
    fun `summaries remember which playlists an entry created`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("Fresh")
        val freshId = f.repository.playlists.value.first { it.name == "Fresh" }.id
        f.history.awaitIdle()
        assertEquals(listOf(freshId), f.history.summaries.value.first().createdPlaylistIds)
    }

    @Test
    fun `undoing a batch playlist deletion restores the original playlist order`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("B")
        f.repository.createPlaylist("C")
        val order = f.repository.playlists.value.map { it.id }
        f.repository.deletePlaylistsWithResult(order.take(2))

        f.repository.undoHistoryEntry(f.latestId())

        assertEquals(order, f.repository.playlists.value.map { it.id })
    }

    @Test
    fun `scoped rollback marks a shared entry reverted only for that playlist`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("Other")
        val otherId = f.repository.playlists.value.first { it.name == "Other" }.id
        val version = f.syncStore.getSyncMutationVersion()
        val remote = f.repository.playlists.value.map { playlist ->
            when (playlist.id) {
                PLAYLIST_ID -> playlist.copy(name = "Mix Remote")
                otherId -> playlist.copy(name = "Other Remote")
                else -> playlist
            }
        }
        assertTrue(f.repository.applySyncedPlaylistsIfUnchanged(remote, version))
        val syncId = f.latestId()

        f.repository.rollbackHistoryBefore(syncId, PLAYLIST_ID)
        val rollbackId = f.latestId()
        val sync = f.history.summaries.value.first { it.id == syncId }

        assertNull(sync.revertedBy)
        assertEquals(rollbackId, sync.revertingEntryFor(PLAYLIST_ID))
        assertNull(sync.revertingEntryFor(otherId))
        assertEquals("Mix", f.repository.playlists.value.first { it.id == PLAYLIST_ID }.name)

        // 在 A 的视图里重做只重新应用 A 的部分
        f.repository.undoHistoryEntry(rollbackId)
        assertEquals("Mix Remote", f.repository.playlists.value.first { it.id == PLAYLIST_ID }.name)
        assertEquals("Other Remote", f.repository.playlists.value.first { it.id == otherId }.name)
    }

    @Test
    fun `redoing a rollback of separate deletions keeps each deletion apart`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("B")
        f.repository.createPlaylist("C")
        val order = f.repository.playlists.value.map { it.id }
        f.repository.deletePlaylistsWithResult(listOf(order[0]))
        val firstDelete = f.latestId()
        f.repository.deletePlaylistsWithResult(listOf(order[1]))

        f.repository.rollbackHistoryBefore(firstDelete, null)
        assertEquals(order, f.repository.playlists.value.map { it.id })
        f.repository.undoHistoryEntry(f.latestId())
        assertEquals(listOf(order[2]), f.repository.playlists.value.map { it.id })

        // 撤销回退时两次删除合并成一条记录，重做必须按两次提交分别恢复，否则顺序会错
        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(f.latestId()).status)
        assertEquals(order, f.repository.playlists.value.map { it.id })
    }

    @Test
    fun `rollback stops without changes when an entry in between is unreadable`() = runBlocking {
        val f = fixture()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(1)))
        val firstStep = f.latestId()
        f.repository.renamePlaylist(PLAYLIST_ID, "Renamed")
        val renameStep = f.latestId()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(7)))
        val edited = f.songIds()
        f.history.awaitIdle()
        val entriesBefore = f.history.summaries.value.map { it.id }
        File(tempFolder.root, "history/entries/$renameStep.json.gz").writeText("not gzip")

        val result = f.repository.rollbackHistoryBefore(firstStep, PLAYLIST_ID)

        assertEquals(LocalPlaylistHistoryRevertStatus.UNREADABLE, result.status)
        assertEquals(edited, f.songIds())
        assertEquals("Renamed", f.repository.playlists.value.single().name)
        f.history.awaitIdle()
        assertEquals(entriesBefore, f.history.summaries.value.map { it.id })
    }

    @Test
    fun `restoring a batch deletion keeps every restored name unique`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("Mix_2")
        val secondId = f.repository.playlists.value.first { it.name == "Mix_2" }.id
        f.repository.deletePlaylistsWithResult(listOf(PLAYLIST_ID, secondId))
        val deleteId = f.latestId()
        f.repository.createPlaylist("Mix")

        f.repository.undoHistoryEntry(deleteId)

        val names = f.repository.playlists.value.associate { it.id to it.name }
        assertEquals("Mix_2", names[secondId])
        assertEquals("Mix_3", names[PLAYLIST_ID])
        assertEquals(names.size, names.values.map { it.lowercase() }.toSet().size)
    }

    @Test
    fun `undoing a sync that created and deleted playlists restores the original order`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("B")
        f.repository.createPlaylist("C")
        val order = f.repository.playlists.value.map { it.id }
        val version = f.syncStore.getSyncMutationVersion()
        val current = f.repository.playlists.value
        // 一次同步：[A,B,C] -> [X,A,C]
        val remote = listOf(LocalPlaylist(id = 9_000L, name = "X")) + current.filter { it.id != order[1] }
        assertTrue(f.repository.applySyncedPlaylistsIfUnchanged(remote, version))

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(f.latestId()).status)

        assertEquals(order, f.repository.playlists.value.map { it.id })
    }

    @Test
    fun `a failed history write is not mistaken for an older entry of the same kind`() = runBlocking {
        val f = fixture()
        val identities = { f.repository.playlists.value.single().songs.map { it.identity() } }
        withLocalPlaylistHistoryAction(LocalPlaylistHistoryAction.APPLY_SORT) {
            f.repository.reorderSongs(PLAYLIST_ID, identities().reversed())
        }
        val boundary = f.history.latestEntryId()
        assertEquals(
            boundary,
            f.history.entryRecordedAfter(null, LocalPlaylistHistoryAction.APPLY_SORT, PLAYLIST_ID)
        )
        // 让之后的记录写不进去
        val entries = File(tempFolder.root, "history/entries")
        entries.deleteRecursively()
        entries.writeText("blocked")

        withLocalPlaylistHistoryAction(LocalPlaylistHistoryAction.APPLY_SORT) {
            f.repository.reorderSongs(PLAYLIST_ID, identities().reversed())
        }

        assertNull(f.history.entryRecordedAfter(boundary, LocalPlaylistHistoryAction.APPLY_SORT, PLAYLIST_ID))
    }

    @Test
    fun `a newer undo in one playlist wins over an older global undo`() = runBlocking {
        val f = fixture()
        f.repository.createPlaylist("Other")
        val otherId = f.repository.playlists.value.first { it.name == "Other" }.id
        val version = f.syncStore.getSyncMutationVersion()
        val remote = f.repository.playlists.value.map { it.copy(name = it.name + " Remote") }
        assertTrue(f.repository.applySyncedPlaylistsIfUnchanged(remote, version))
        val syncId = f.latestId()

        f.repository.undoHistoryEntry(syncId)
        val globalUndo = f.latestId()
        // 在 A 里重做，再在 A 里撤销原记录
        f.repository.undoHistoryEntry(globalUndo, PLAYLIST_ID)
        assertEquals("Mix Remote", f.repository.playlists.value.first { it.id == PLAYLIST_ID }.name)
        f.repository.undoHistoryEntry(syncId, PLAYLIST_ID)
        val scopedUndo = f.latestId()

        assertEquals("Mix", f.repository.playlists.value.first { it.id == PLAYLIST_ID }.name)
        val sync = f.history.summaries.value.first { it.id == syncId }
        assertEquals(scopedUndo, sync.revertingEntryFor(PLAYLIST_ID))
        assertEquals(globalUndo, sync.revertingEntryFor(otherId))
        assertEquals(globalUndo, sync.revertingEntryFor(null))
    }

    @Test
    fun `undoing a favorites removal keeps the original added date`() = runBlocking {
        val f = fixture()
        val favorites = (1..3).map { localSong(it).copy(membershipAddedAtMs = it * 1_000L) }
        f.repository.updatePlaylists(
            f.repository.playlists.value +
                LocalPlaylist(id = FavoritesPlaylist.SYSTEM_ID, name = "Favorites", songs = favorites.toMutableList())
        )
        val before = f.songIds(FavoritesPlaylist.SYSTEM_ID)
        f.repository.removeFromFavorites(favorites[1])
        assertEquals(before - 2L, f.songIds(FavoritesPlaylist.SYSTEM_ID))

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(f.latestId()).status)

        val restored = f.repository.playlists.value.first { it.id == FavoritesPlaylist.SYSTEM_ID }.songs
        assertEquals(before, restored.map { it.id })
        // 按添加日期排序时撤销回来的歌应留在原位置，而不是变成最新添加
        assertEquals(2_000L, restored.first { it.id == 2L }.membershipAddedAtMs)
    }

    @Test
    fun `undoing a batch of added songs keeps the one that was deleted and added again`() = runBlocking {
        val f = fixture()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(8), localSong(9)))
        val addId = f.latestId()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(8)))
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(8)))

        assertEquals(LocalPlaylistHistoryRevertStatus.PARTIAL, f.repository.undoHistoryEntry(addId).status)

        assertEquals((1L..5L).toSet() + 8L, f.songIds().toSet())
    }

    @Test
    fun `undoing an addition keeps the song another device also added`() = runBlocking {
        val syncStore = RecordingSyncMutationStore()
        val f = fixture(syncStore = syncStore)
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(remoteNeteaseSong(id = 8L), remoteNeteaseSong(id = 9L)))
        val addId = f.latestId()
        val mine = f.song(8L).syncMembershipTokens.orEmpty()
        val tablet = SyncCausalToken(deviceId = "tablet", counter = 7L)
        f.changeSong(8L) { it.copy(syncMembershipTokens = mine + tablet) }

        assertEquals(LocalPlaylistHistoryRevertStatus.PARTIAL, f.repository.undoHistoryEntry(addId).status)

        assertEquals((1L..5L).toSet() + 8L, f.songIds().toSet())
        assertEquals(listOf(tablet), f.song(8L).syncMembershipTokens)
        val deleted = syncStore.applied.flatMap { it.addedSongDeletions }.associate { it.songId to it.removedMembershipTokens }
        assertEquals("the other device keeps its own copy of the song", mine, deleted[8L])
        assertEquals(setOf(8L, 9L), deleted.keys)
    }

    @Test
    fun `a song another device also added stays after it was deleted and restored`() = runBlocking {
        val tablet = SyncCausalToken(deviceId = "tablet", counter = 7L)
        val f = fixture(syncStore = RecordingSyncMutationStore())
        val restoreWays = listOf<suspend (List<LocalPlaylistSongDeleteResult>) -> Unit>(
            { deleted -> assertTrue(f.repository.restoreDeletedSongs(deleted)) },
            { f.repository.undoHistoryEntry(f.latestId()) }
        )
        restoreWays.forEachIndexed { index, restore ->
            val shared = 8L + 10 * index
            f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(remoteNeteaseSong(id = shared), remoteNeteaseSong(id = shared + 1)))
            val addId = f.latestId()
            f.changeSong(shared) { it.copy(syncMembershipTokens = it.syncMembershipTokens.orEmpty() + tablet) }
            restore(f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(f.song(shared), f.song(shared + 1))))
            assertTrue(setOf(shared, shared + 1).all { it in f.songIds() })

            assertEquals(LocalPlaylistHistoryRevertStatus.PARTIAL, f.repository.undoHistoryEntry(addId).status)
            assertTrue("the tablet added it too", shared in f.songIds())
            assertTrue("only this device added it", shared + 1 !in f.songIds())
        }
    }

    @Test
    fun `an addition can be undone again after it was redone`() = runBlocking {
        val f = fixture()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(9)))
        val addId = f.latestId()
        repeat(2) {
            f.repository.undoHistoryEntry(addId)
            f.repository.undoHistoryEntry(f.latestId())
            assertTrue("redone", 9L in f.songIds())
        }

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(addId).status)

        assertEquals((1L..5L).toSet(), f.songIds().toSet())
    }

    @Test
    fun `an added song whose deletion was undone still belongs to that addition`() = runBlocking {
        val f = fixture()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(9)))
        val addId = f.latestId()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(9)))
        f.repository.undoHistoryEntry(f.latestId())
        f.repository.deletePlaylist(PLAYLIST_ID)
        f.repository.undoHistoryEntry(f.latestId())
        assertTrue(9L in f.songIds())

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(addId).status)

        assertEquals((1L..5L).toSet(), f.songIds().toSet())
    }

    @Test
    fun `an added song restored from the delete message still belongs to that addition`() = runBlocking {
        val f = fixture()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(8), localSong(9)))
        val addId = f.latestId()
        val deleted = f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(8), localSong(9)))
        val deleteId = f.latestId()

        assertTrue(f.repository.restoreDeletedSongs(deleted))
        assertEquals(LocalPlaylistHistoryAction.UNDO, f.actions().first())
        assertEquals(f.latestId(), f.history.summaries.value.first { it.id == deleteId }.revertedBy)

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(addId).status)
        assertEquals((1L..5L).toSet(), f.songIds().toSet())
    }

    @Test
    fun `an older backup import is undone completely although its songs are dated after it`() = runBlocking {
        val f = fixture()
        val imported = (11..60).map(::localSong)
        withLocalPlaylistHistoryAction(LocalPlaylistHistoryAction.IMPORT_BACKUP) {
            f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, imported)
        }
        val importId = f.latestId()
        val importedAt = forgetMarks(importId)
        imported.forEachIndexed { index, song ->
            f.changeSong(song.id) { it.copy(addedAt = importedAt + imported.size - index, membershipAddedAtMs = null) }
        }
        f.changeSong(60L) { it.copy(addedAt = importedAt + 1_000L) }

        assertEquals(LocalPlaylistHistoryRevertStatus.PARTIAL, f.repository.undoHistoryEntry(importId).status)

        assertEquals("only the song added again later stays", (1L..5L).toSet() + 60L, f.songIds().toSet())
    }

    @Test
    fun `undoing a rollback takes back songs that the same undo had just restored`() = runBlocking {
        val f = fixture()
        val original = f.songIds()
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(1)))
        val firstStep = f.latestId()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(1)))
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(1)))
        val edited = f.songIds()
        f.repository.rollbackHistoryBefore(firstStep, PLAYLIST_ID)
        assertEquals(original, f.songIds())

        assertEquals(LocalPlaylistHistoryRevertStatus.DONE, f.repository.undoHistoryEntry(f.latestId()).status)

        assertEquals(edited, f.songIds())
    }

    @Test
    fun `an older record without marks only takes back songs that were not added again`() = runBlocking {
        val f = fixture()
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(8), localSong(9)))
        val addId = f.latestId()
        val addedAt = forgetMarks(addId)
        f.repository.removeSongsFromPlaylistByIdentityWithResult(PLAYLIST_ID, listOf(localSong(8)))
        f.repository.addPreparedSongsToPlaylist(PLAYLIST_ID, listOf(localSong(8)))
        // 同一毫秒里跑完时分不出先后，把重新添加的时间推后
        f.changeSong(8L) { it.copy(membershipAddedAtMs = addedAt + 1_000L) }

        assertEquals(LocalPlaylistHistoryRevertStatus.PARTIAL, f.repository.undoHistoryEntry(addId).status)

        assertEquals((1L..5L).toSet() + 8L, f.songIds().toSet())
    }

    private companion object {
        const val PLAYLIST_ID = 42L
    }
}
