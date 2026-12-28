package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.SongLabel
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.library.adoptEdits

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

    /** 编辑页开着的时候同步来了新歌词，只改名字不能把旧歌词又写回去 */
    @Test
    fun savingTheNameKeepsLyricsThatArrivedMeanwhile() = runTest {
        val phone = Device("手机", clock).withPlaylist()
        val edits = SongEditStore(phone.context)
        val shown = phone.shown("跑步", "1")
        edits.save(shown, SongEdit(lyric = "[00:01.00]刚同步来的", lyricOffsetMs = 200))
        val sent = suspend { phone.sync.snapshot().use { data -> data.data.playlists.single { it.name == "跑步" }.songs.single { it.id == 1L }.lyricSyncRevision } }
        val revision = sent()
        assertEquals("新名字", edits.saveInfo(shown, "新名字", null, null).title)
        assertEquals(SongEdit(title = "新名字", lyric = "[00:01.00]刚同步来的", lyricOffsetMs = 200), edits.edit(shown.key))
        assertEquals(revision, sent())
        assertEquals(shown.title, edits.saveInfo(shown, null, null, null).title)
    }

    /** 只改了歌手：之前自己改过的歌名、编辑页开着时别的设备改的封面，都要留着 */
    @Test
    fun savingOneLabelKeepsTheOthers() = runTest {
        val phone = Device("手机", clock).withPlaylist()
        val edits = SongEditStore(phone.context)
        edits.save(phone.shown("跑步", "1"), SongEdit(title = "我起的名字"))
        val shown = phone.shown("跑步", "1")
        edits.save(shown, SongEdit(title = "我起的名字", coverUrl = "https://a/new.jpg"))
        val updated = edits.saveInfo(shown, null, "我写的歌手", null, kept = setOf(SongLabel.TITLE, SongLabel.COVER))
        assertEquals(listOf("我起的名字", "我写的歌手", "https://a/new.jpg"), listOf(updated.title, updated.artist, updated.coverUrl))
        assertEquals(SongEdit(title = "我起的名字", artist = "我写的歌手", coverUrl = "https://a/new.jpg"), edits.edit(shown.key))
    }

    /** 不在歌单里、只在历史里的歌，别的设备后来换的歌词也要换过来，本机改的歌名和封面不动 */
    @Test
    fun newerLyricsReachSongsThatAreOnlyInTheHistory() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        val edits = SongEditStore(phone.context)
        val received = SongEditStore(tablet.context)
        suspend fun send() = phone.sync.snapshot().use { assertTrue(tablet.sync.apply(it, true, tablet.sync.mutationVersion())) }
        suspend fun lyric() = received.edit("netease:1")?.lyric
        phone.library.recordPlay(song("1"))
        edits.save(song("1"), SongEdit(lyric = "第一版"))
        send()
        assertEquals("第一版", lyric())

        received.save(song("1"), SongEdit(title = "平板上的名字", coverUrl = "covers/own.jpg", lyric = "第一版", lyricOffsetMs = 200))
        edits.save(song("1"), SongEdit(lyric = "第二版", translation = "second", lyricSource = "QQ_MUSIC", lyricSongId = "9"))
        send()
        val kept = SongEdit(title = "平板上的名字", coverUrl = "covers/own.jpg", lyricOffsetMs = 200)
        assertEquals(kept.copy(lyric = "第二版", translation = "second", lyricSource = "QQ_MUSIC", lyricSongId = "9"), received.edit("netease:1"))
        send()
        assertEquals("第二版", lyric())

        edits.save(song("1"), SongEdit())
        send()
        assertEquals(kept, received.edit("netease:1"), "恢复成平台的歌词也要跟着恢复")

        received.save(song("1"), kept.copy(lyric = "平板后改的"))
        send()
        assertEquals("平板后改的", lyric(), "旧的不能盖住新的")
    }

    /** 备份里同一首歌可能有好几份歌词，和先后顺序无关 */
    @Test
    fun theNewestOfSeveralLyricsIsKept() = runTest {
        val device = Device("手机", clock)
        val sync = checkNotNull(SongMapping.toSync(song("1")))
        val copies = listOf(3L to "新的", 2L to "旧的").map { (revision, text) ->
            sync.copy(matchedLyric = text, lyricSyncEdited = true, lyricSyncRevision = revision) to song("1")
        }
        device.context.edit { adoptEdits(copies, onlyMissing = true) }
        assertEquals("新的", SongEditStore(device.context).edit("netease:1")?.lyric)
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
