package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.PlaylistAction
import moe.ouom.neriplayer.kmp.library.PlaylistHistory
import moe.ouom.neriplayer.kmp.library.RevertOutcome
import moe.ouom.neriplayer.kmp.library.SyncRowKind
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.playlistJoin
import moe.ouom.neriplayer.kmp.library.syncRows
import moe.ouom.neriplayer.kmp.library.toText

class PlaylistHistoryTest {
    private var clock = 1_000_000L
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { clock++ }
    private val store = LibraryStore(context)
    private val history = PlaylistHistory(context)

    private suspend fun ids(playlist: Long) = store.playlistSongs(playlist).map { it.id }
    private suspend fun names() = store.playlists().map { it.name }.dropLast(1)
    private fun keys(vararg ids: Int) = ids.map { "netease:$it" }

    @Test
    fun everyEditIsRecordedAndCanBeUndone() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(5))
        clock += LONG
        store.reorderPlaylist(id, keys(5, 1, 2, 3, 4))
        store.removeFromPlaylist(id, keys(1, 3))
        store.renamePlaylist(id, "夜跑")
        assertEquals(
            listOf(PlaylistAction.RENAME, PlaylistAction.REMOVE_SONGS, PlaylistAction.REORDER, PlaylistAction.ADD_SONGS, PlaylistAction.CREATE),
            history.list(0).map { it.action }
        )
        val (rename, remove, reorder, add) = history.list(id)
        assertEquals("跑步" to "夜跑", rename.renamedFrom to rename.renamedTo)
        assertEquals(1, reorder.movedCount)
        assertEquals(songs(3).map { it.title }, add.samples)
        assertEquals(RevertOutcome.DONE, history.undo(remove.id, id))
        assertEquals(listOf("5", "1", "2", "3", "4"), ids(id))
        assertEquals(RevertOutcome.DONE, history.undo(reorder.id, id))
        assertEquals(listOf("1", "2", "3", "4", "5"), ids(id))
        assertEquals(RevertOutcome.DONE, history.undo(rename.id, 0))
        assertEquals("跑步", store.playlists().single { it.id == id }.name)
        assertEquals(RevertOutcome.NOTHING_TO_DO, history.undo(remove.id, id))
        assertEquals(2, history.songs(remove.id, id).removed.size)
    }

    @Test
    fun undoingAnUndoRedoesTheChange() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(3))
        val add = history.list(id).first()
        history.undo(add.id, id)
        assertTrue(ids(id).isEmpty())
        val undone = history.list(id).single { it.id == add.id }
        assertTrue(undone.isReverted)
        history.undo(undone.revertingId, id)
        assertEquals(listOf("1", "2", "3"), ids(id))
        assertFalse(history.list(id).single { it.id == add.id }.isReverted)
        val redo = history.list(id).first()
        assertTrue(redo.isRedo)
        assertEquals(PlaylistAction.ADD_SONGS, redo.origin?.action)
        assertFalse(history.list(id)[1].isRedo)
    }

    @Test
    fun deletedPlaylistsComeBackInPlace() = runTest {
        val first = store.createPlaylist("一")
        val second = store.createPlaylist("二")
        val third = store.createPlaylist("三")
        store.addToPlaylist(second, songs(3))
        store.deletePlaylists(listOf(first, second))
        store.createPlaylist("二")
        val deletion = history.list(0).single { it.action == PlaylistAction.DELETE }
        assertEquals(3, deletion.removedCount)
        assertEquals(RevertOutcome.DONE, history.undo(deletion.id, 0))
        assertEquals(listOf("一", "二 2", "三", "二"), names())
        assertEquals(listOf("1", "2", "3"), ids(second))
        assertEquals(third, store.playlists()[2].id)
    }

    /** 另一台设备时钟更快，它的删除记录比这台手机的时间还晚 */
    @Test
    fun anUndoneDeletionIsNewerThanItsRecordOnASlowClock() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(2))
        store.deletePlaylists(listOf(id))
        val deletedAt = clock + LONG
        context.database.transaction { execute("UPDATE playlist_deletions SET deleted_at = ? WHERE playlist_id = ?", deletedAt, id) }
        val deletion = history.list(0).first { it.action == PlaylistAction.DELETE }
        assertEquals(RevertOutcome.DONE, history.undo(deletion.id, 0))
        suspend fun version() = context.database.use { queryOne("SELECT updated_at FROM playlists WHERE id = ?", id) { it.getLong(0) } }
        assertEquals(deletedAt + 1, version())
        // 接着编辑或再删一次，也不能退回本机的时间
        store.renamePlaylist(id, "夜跑")
        store.addToPlaylist(id, songs(3))
        val edited = version()!!
        assertTrue(edited > deletedAt + 1)
        // 第二次是旧页面上重复提交的
        repeat(2) { store.deletePlaylists(listOf(id)) }
        val again = context.database.use { queryOne("SELECT deleted_at FROM playlist_deletions WHERE playlist_id = ?", id) { it.getLong(0) } }
        assertEquals(edited, again)
    }

    @Test
    fun aNewPlaylistNeverTakesTheIdOfADeletedOne() = runTest {
        val id = store.createPlaylist("跑步")
        // 编号来自时钟更快的设备
        val ahead = id + LONG
        context.database.transaction { execute("UPDATE playlists SET id = ? WHERE id = ?", ahead, id) }
        store.deletePlaylists(listOf(ahead))
        assertTrue(store.createPlaylist("睡前") > ahead)
    }

    @Test
    fun rollingBackUndoesEverythingAfterIt() = runTest {
        val id = store.createPlaylist("跑步")
        val other = store.createPlaylist("睡前")
        store.addToPlaylist(id, songs(4))
        store.removeFromPlaylist(id, keys(2))
        store.addToPlaylist(other, songs(2))
        clock += LONG
        store.reorderPlaylist(id, keys(4, 3, 1))
        store.addToPlaylist(id, songs(6))
        val removal = history.list(id).single { it.action == PlaylistAction.REMOVE_SONGS }
        assertEquals(3, removal.rollbackSteps)
        assertEquals(RevertOutcome.DONE, history.rollBack(removal.id, id))
        assertEquals(listOf("1", "2", "3", "4"), ids(id))
        assertEquals(listOf("1", "2"), ids(other))
        val rollback = history.list(id).first()
        assertEquals(PlaylistAction.ROLLBACK to 3, rollback.action to rollback.revertedCount)
        history.undo(rollback.id, id)
        assertEquals(listOf("2", "5", "6", "4", "3", "1"), ids(id))
        assertEquals(RevertOutcome.MISSING, history.rollBack(1, id))
    }

    @Test
    fun draggingSeveralTimesIsOneStep() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(4))
        store.reorderPlaylist(id, keys(2, 1, 3, 4))
        store.reorderPlaylist(id, keys(2, 1, 4, 3))
        val steps = history.list(id)
        assertEquals(3, steps.size)
        assertEquals(2, steps.first().movedCount)
        history.undo(steps.first().id, id)
        assertEquals(listOf("1", "2", "3", "4"), ids(id))
        clock += LONG
        store.reorderPlaylist(id, keys(4, 1, 2, 3))
        store.reorderPlaylist(id, keys(1, 2, 3, 4))
        assertEquals(PlaylistAction.UNDO, history.list(id).first().action, "拖回原位等于没动过")
    }

    @Test
    fun laterChangesAreNotOverwritten() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(3))
        store.renamePlaylist(id, "夜跑")
        val rename = history.list(id).first()
        store.renamePlaylist(id, "晨跑")
        assertEquals(RevertOutcome.PARTIAL, history.undo(rename.id, id))
        assertEquals("晨跑", store.playlists().single { it.id == id }.name)
        store.removeFromPlaylist(id, keys(2))
        val removal = history.list(id).first()
        store.addToPlaylist(id, songs(2))
        assertEquals(listOf("2", "1", "3"), ids(id))
        assertEquals(RevertOutcome.NOTHING_TO_DO, history.undo(removal.id, id))
        assertEquals(1, history.deletedByUndo(history.list(id).last().id, id).size)
    }

    @Test
    fun aSongAddedAgainStaysWhenItsFirstAdditionIsUndone() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(2))
        val add = history.list(id).first()
        store.removeFromPlaylist(id, keys(1))
        store.addToPlaylist(id, songs(1))
        assertEquals(RevertOutcome.PARTIAL, history.undo(add.id, id))
        assertEquals(listOf("1"), ids(id), "后来重新加的那首是用户的新决定")
        assertEquals(RevertOutcome.PARTIAL, history.undo(add.id, id))
        assertEquals(listOf("1"), ids(id))
        assertEquals(RevertOutcome.DONE, history.rollBack(add.id, id), "回退照样回到加歌之前")
        assertTrue(ids(id).isEmpty())
    }

    @Test
    fun aSongThatCameBackThroughUndoStillBelongsToItsAddition() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(3))
        val add = history.list(id).first()
        store.removeFromPlaylist(id, keys(2))
        history.undo(history.list(id).first().id, id)
        assertEquals(listOf("1", "2", "3"), ids(id))
        assertEquals(RevertOutcome.DONE, history.undo(add.id, id))
        assertTrue(ids(id).isEmpty())
        // 重做、连歌单一起删掉又恢复，歌都换了编号，再撤销一次
        history.undo(history.list(id).first().id, id)
        assertEquals(listOf("1", "2", "3"), ids(id))
        store.deletePlaylists(listOf(id))
        history.undo(history.list(id).first().id, id)
        assertEquals(listOf("1", "2", "3"), ids(id))
        assertEquals(RevertOutcome.DONE, history.undo(add.id, id))
        assertTrue(ids(id).isEmpty())
    }

    /** 新加的歌总要排在现有的歌后面，别的设备时钟更快时，先后两次加入记的是同一个时间 */
    @Test
    fun aFastClockElsewhereDoesNotMixUpTwoAdditions() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, listOf(song("9")))
        context.database.transaction { execute("UPDATE playlist_items SET added_at = ? WHERE playlist_id = ?", clock + LONG, id) }
        suspend fun joinedAt() = context.database.use { playlistJoin(id, "netease:1")!!.joinedAt }
        store.addToPlaylist(id, songs(1))
        val add = history.list(id).first()
        val first = joinedAt()
        store.removeFromPlaylist(id, keys(1))
        store.addToPlaylist(id, songs(1))
        assertEquals(first, joinedAt())
        assertEquals(RevertOutcome.PARTIAL, history.undo(add.id, id))
        assertEquals(listOf("1", "9"), ids(id))
    }

    @Test
    fun aSongAnotherDeviceAddedTooIsNotTakenAway() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(3))
        val add = history.list(id).first()
        val own = tokens(id, 1)
        // 同步把两边加入的编号合在一起；第二首是别的设备删掉又加回来的，只剩它的编号
        setTokens(id, 1, "$own\nother:7")
        setTokens(id, 2, "other:9")
        assertEquals(RevertOutcome.PARTIAL, history.undo(add.id, id))
        assertEquals(listOf("1", "2"), ids(id))
        assertEquals(listOf("other:7", "other:9"), listOf(tokens(id, 1), tokens(id, 2)))
        val removed = context.database.use { syncRows(SyncRowKind.SONG_DELETION, SyncPlaylistSongDeletion.serializer()) }
            .associate { it.songId to it.removedMembershipTokens.toText() }
        assertEquals(own, removed[1L], "只告诉别的设备取消了自己那一次")
        assertFalse(2L in removed)
        assertTrue(3L in removed)
    }

    /** 旧版本留下的记录只写了歌名，认不出是哪一次加的 */
    @Test
    fun anOldRecordOnlyTakesBackWhatWasNotAddedLater() = runTest {
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(2))
        val add = history.list(id).first()
        context.database.transaction {
            val payload = queryOne("SELECT payload FROM playlist_changes WHERE id = ?", add.id) { it.getText(0) }!!
            val old = payload.replace(Regex(",\"(joinedAt\":\\d+|tokens\":\"[^\"]*\")"), "")
            assertFalse("joinedAt" in old || "tokens" in old)
            execute("UPDATE playlist_changes SET payload = ? WHERE id = ?", old, add.id)
        }
        clock += LONG
        store.removeFromPlaylist(id, keys(1))
        store.addToPlaylist(id, songs(1))
        assertEquals(RevertOutcome.PARTIAL, history.undo(add.id, id))
        assertEquals(listOf("1"), ids(id))
    }

    private suspend fun tokens(playlist: Long, song: Int) = context.database.use { playlistJoin(playlist, "netease:$song")!!.tokens.toText() }

    private suspend fun setTokens(playlist: Long, song: Int, tokens: String) = context.database.transaction {
        execute("UPDATE playlist_items SET tokens = ? WHERE playlist_id = ? AND song_key = ?", tokens, playlist, "netease:$song")
    }

    @Test
    fun oldAndClearedRecordsDisappear() = runTest {
        val id = store.createPlaylist("跑步")
        val other = store.createPlaylist("睡前")
        store.deletePlaylists(listOf(id, other))
        history.clear(id)
        assertEquals(listOf(listOf(other), listOf(other)), history.list(0).map { it.playlistIds })
        assertTrue(history.list(id).isEmpty())
        clock += 31 * 24 * 3_600_000L
        store.setFavorite(songs(1).single(), true)
        assertEquals(listOf(PlaylistAction.ADD_SONGS), history.list(0).map { it.action })
        repeat(310) { store.setFavorite(songs(1).single(), it % 2 == 1) }
        assertEquals(300, history.list(0).size)
        history.clear(0)
        assertTrue(history.list(0).isEmpty())
    }

    @Test
    fun importsJoinAPlaylistWithTheSameName() = runTest {
        val (id, count) = store.importInto("外部歌单", songs(2))
        assertEquals(2, count)
        assertEquals(id to 3, store.importInto("外部歌单 ", songs(5)))
        assertEquals(listOf("3", "4", "5", "1", "2"), ids(id))
        assertEquals(listOf(PlaylistAction.IMPORT, PlaylistAction.IMPORT), history.list(id).map { it.action })
    }

    private companion object {
        /** 超过连续拖动算一次的时间 */
        const val LONG = 10 * 60_000L
    }
}
