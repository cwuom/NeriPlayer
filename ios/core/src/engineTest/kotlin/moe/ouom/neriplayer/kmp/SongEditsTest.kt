package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore

class SongEditsTest {
    private var time = 1_790_000_000_000L
    private val clock = { time++ }

    private suspend fun Device.shown(playlist: String, id: String) =
        library.playlistSongs(library.playlists().single { it.name == playlist }.id).single { it.id == id }

    private suspend fun Device.withPlaylist(): Device = also {
        library.ensureFavorites()
        library.addToPlaylist(library.createPlaylist("跑步"), listOf(song("1"), song("2")))
    }

    @Test
    fun editedSongLooksTheSameEverywhereAndCanBeRestored() = runTest {
        val phone = Device("手机", clock).withPlaylist()
        val edits = SongEditStore(phone.context)
        val original = phone.shown("跑步", "1")
        val renamed = edits.save(original, SongEdit(title = "新名字", coverUrl = "https://a/b.jpg", lyricOffsetMs = 250))
        assertEquals("新名字", renamed.title)
        assertEquals(renamed, phone.shown("跑步", "1"))
        // 平台列表里还是原来的名字，播放和计入历史时要换成改过的
        assertEquals("新名字", edits.decorate(original).title)
        phone.library.recordPlay(original)
        assertEquals("新名字", phone.library.recentlyPlayed(1).single().song.title)
        assertEquals(original, edits.original(renamed))
        assertEquals(original, edits.save(renamed, SongEdit()))
        assertNull(edits.edit(original.key))
        assertEquals(original, phone.shown("跑步", "1"))
    }

    @Test
    fun editsReachTheOtherDevice() = runTest {
        val phone = Device("手机", clock).withPlaylist()
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        val edit = SongEdit(title = "新名字", artist = "新歌手", lyric = "[00:01.00]改过的词", translation = "[00:01.00]译文", lyricOffsetMs = -300)
        SongEditStore(phone.context).save(phone.shown("跑步", "1"), edit)
        suspend fun send() = phone.sync.snapshot().use { data ->
            val sent = data.data.playlists.single { it.name == "跑步" }.songs.single { it.id == 1L }
            assertEquals(song("1").title, sent.name)
            assertTrue(tablet.sync.apply(data, true, tablet.sync.mutationVersion()))
            sent
        }
        val sent = send()
        assertEquals(listOf("新名字", "新歌手"), listOf(sent.customName, sent.customArtist))
        assertEquals(true, sent.lyricSyncEdited)
        val received = SongEditStore(tablet.context)
        assertEquals(edit, received.edit("netease:1"))
        assertEquals("新名字", tablet.shown("跑步", "1").title)

        SongEditStore(phone.context).save(phone.shown("跑步", "1"), SongEdit())
        assertEquals(false, send().lyricSyncEdited)
        assertEquals(SongEdit(), assertNotNull(received.edit("netease:1")))
        assertEquals(song("1").title, tablet.shown("跑步", "1").title)
    }

    @Test
    fun ownPictureSurvivesSync() = runTest {
        val phone = Device("手机", clock).withPlaylist()
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        val edits = SongEditStore(phone.context)
        val picture = "covers/own.jpg"
        suspend fun send(from: Device, to: Device) =
            from.sync.snapshot().use { assertTrue(to.sync.apply(it, true, to.sync.mutationVersion())) }
        edits.save(phone.shown("跑步", "1"), SongEdit(coverUrl = picture))
        repeat(2) {
            send(phone, tablet)
            send(tablet, phone)
        }
        assertEquals(picture, edits.edit("netease:1")?.coverUrl)
        assertEquals(picture, phone.shown("跑步", "1").coverUrl)

        // 别的设备把歌名改回去，自己选的封面还在
        edits.save(phone.shown("跑步", "1"), SongEdit(title = "新名字", coverUrl = picture))
        send(phone, tablet)
        SongEditStore(tablet.context).save(tablet.shown("跑步", "1"), SongEdit())
        send(tablet, phone)
        assertEquals(SongEdit(coverUrl = picture), edits.edit("netease:1"))
        assertEquals(song("1").title, phone.shown("跑步", "1").title)

        edits.save(phone.shown("跑步", "1"), SongEdit())
        send(phone, tablet)
        send(tablet, phone)
        assertNull(edits.edit("netease:1"))
        assertEquals(song("1").coverUrl, phone.shown("跑步", "1").coverUrl)
    }

    @Test
    fun addingAnEditedSongKeepsTheEditForSync() = runTest {
        val phone = Device("手机", clock).withPlaylist()
        SongEditStore(phone.context).save(phone.shown("跑步", "1"), SongEdit(title = "新名字"))
        phone.library.addToPlaylist(phone.library.createPlaylist("另一张"), listOf(song("1")))
        phone.sync.snapshot().use { data ->
            assertEquals("新名字", data.data.playlists.single { it.name == "另一张" }.songs.single().customName)
        }
    }
}
