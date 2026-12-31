package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.LibraryBackup
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.net.NeriException

/** 恢复备份以前在这台设备上改过的歌曲信息，第一次同步时要留下，也只留下真的改过的 */
class RestoredEditsTest {
    private var time = 1_790_000_000_000L
    private val clock = { time++ }
    private val path = temporaryDatabasePath() + ".json"
    private val song = song("8")

    private suspend fun device(name: String) = Device(name, clock).also { it.library.ensureFavorites() }
    private suspend fun Device.edit(edit: SongEdit) = SongEditStore(context).save(song, edit)
    private suspend fun Device.saved() = SongEditStore(context).edit(song.key)
    private suspend fun Device.titles() = library.playlistSongs(-1001).filter { it.key == song.key }.map { it.title }

    /** 手机备份以后又有了 [later] 这些改动，平板在那之后改了 [own]，再把备份恢复到平板上 */
    private suspend fun restored(phone: Device, own: SongEdit, later: suspend Device.() -> Unit): Device {
        phone.library.addToPlaylist(-1001, listOf(song, song("7")))
        phone.backup().write(path)
        phone.later()
        val tablet = device("平板")
        tablet.library.setFavorite(song, true)
        tablet.edit(own)
        tablet.backup().restore(path)
        return tablet
    }

    private fun Device.backup() = LibraryBackup(context, sync) { false }

    /** 平板上只改过歌词或封面，手机上起的歌名不能被平板上“没有改过”的歌名清掉 */
    @Test
    fun onlyWhatWasEditedHereIsKept() = runTest {
        val edits = listOf(SongEdit(lyric = "[00:01.00]平板上的词"), SongEdit(coverUrl = "https://p1.music.126.net/own.jpg"), SongEdit(lyricOffsetMs = 300))
        for (own in edits) {
            val phone = device("手机")
            val tablet = restored(phone, own) { edit(SongEdit(title = "手机上起的名字", lyricOffsetMs = 100)) }
            phone.passHistoryTo(tablet)
            tablet.passHistoryTo(phone)
            for (device in listOf(phone, tablet)) {
                assertEquals(listOf("手机上起的名字"), device.titles(), own.toString())
                assertEquals(own.coverUrl, device.saved()?.coverUrl)
                assertEquals(if (own.lyricOffsetMs == 0L) 100L else own.lyricOffsetMs, device.saved()?.lyricOffsetMs)
            }
        }
    }

    /** 自己恢复原样的和没改过的不一样，不能把云端旧的又找回来 */
    @Test
    fun whatWasClearedHereStaysCleared() = runTest {
        val phone = device("手机")
        phone.library.addToPlaylist(-1001, listOf(song, song("7")))
        phone.backup().write(path)
        phone.edit(SongEdit(title = "手机上起的名字", artist = "手机上写的歌手", lyricOffsetMs = 100))
        val tablet = device("平板")
        tablet.library.setFavorite(song, true)
        tablet.edit(SongEdit(title = "平板上起的名字", coverUrl = "https://p1.music.126.net/own.jpg", lyricOffsetMs = 300))
        tablet.edit(SongEdit(coverUrl = "https://p1.music.126.net/own.jpg"))
        tablet.backup().restore(path)
        phone.passHistoryTo(tablet)
        tablet.passHistoryTo(phone)
        for (device in listOf(phone, tablet)) {
            val saved = device.saved()
            assertEquals(listOf<Any?>(null, "手机上写的歌手", 0L), listOf(saved?.title, saved?.artist, saved?.lyricOffsetMs))
            assertEquals(listOf(song.title), device.titles())
        }
    }

    /** 改过又全部恢复原样，看着和没改过的一样，也不能把云端旧的找回来 */
    @Test
    fun aSongPutBackCompletelyStaysThatWay() = runTest {
        val phone = device("手机")
        phone.library.addToPlaylist(-1001, listOf(song, song("7")))
        phone.backup().write(path)
        phone.edit(SongEdit(title = "手机上起的名字", artist = "手机上写的歌手"))
        val tablet = device("平板")
        tablet.library.setFavorite(song, true)
        tablet.edit(SongEdit(title = "平板上起的名字"))
        tablet.edit(SongEdit())
        tablet.backup().restore(path)
        phone.passHistoryTo(tablet)
        tablet.passHistoryTo(phone)
        for (device in listOf(phone, tablet)) {
            assertEquals(listOf<Any?>(null, "手机上写的歌手"), listOf(device.saved()?.title, device.saved()?.artist))
            assertEquals(listOf(song.title), device.titles())
        }
    }

    /** 改过歌名又恢复原样，之后歌名在别处更新了。这时只换封面，不能把更早的歌名写回去 */
    @Test
    fun aNameUpdatedAfterwardsIsKept() = runTest {
        val phone = device("手机")
        val edits = SongEditStore(phone.context)
        phone.library.addToPlaylist(-1001, listOf(song))
        phone.edit(SongEdit(title = "我起的名字"))
        phone.edit(SongEdit())
        val renamed = song.copy(title = "更新过的名字")
        phone.library.addToPlaylist(phone.library.createPlaylist("另一张"), listOf(renamed))
        assertEquals(renamed.title, edits.original(renamed).title)
        assertEquals(renamed.title, edits.stored(listOf(song.key)).getValue(song.key).title)
        val tablet = device("平板")
        phone.passHistoryTo(tablet)
        edits.save(renamed, SongEdit(coverUrl = "https://p1.music.126.net/own.jpg"))
        assertEquals(listOf(renamed.title), phone.titles())
        assertEquals(renamed.title, edits.original(renamed).title)
        phone.passHistoryTo(tablet)
        assertEquals(listOf(renamed.title), tablet.titles())
    }

    /** 写到一半断了，要么都写好了，要么下次还认得出哪些是自己改的 */
    @Test
    fun aFailedFirstSyncDoesNotForgetWhatWasEditedHere() = runTest {
        val phone = device("手机")
        val tablet = restored(phone, SongEdit(title = "平板上起的名字")) { library.addToPlaylist(-1001, listOf(song("9"))) }
        tablet.context.database.transaction {
            execute("CREATE TRIGGER full BEFORE INSERT ON song_edits WHEN NEW.payload LIKE '%平板上起的名字%' BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        }
        assertFailsWith<NeriException> { phone.passHistoryTo(tablet) }
        tablet.context.database.transaction { execute("DROP TRIGGER full") }
        phone.passHistoryTo(tablet)
        tablet.passHistoryTo(phone)
        for (device in listOf(phone, tablet)) assertEquals(listOf("平板上起的名字"), device.titles())
    }
}
