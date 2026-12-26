package moe.ouom.neriplayer.data.sync.merge.song

import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class SyncSongDetailsTest {
    private val plain = SyncSong(id = 1, name = "song", album = "netease", syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION)
    private val edited = plain.copy(
        customName = "title", customArtist = "singer", customCoverUrl = "https://example.com/cover.jpg", userLyricOffsetMs = 500,
        originalName = "song", originalArtist = "artist", originalCoverUrl = "https://example.com/original.jpg"
    )

    // 与桌面端 song_details.rs 用同一组数据：两端算出的指纹不一样，时间相同时就会各选各的
    @Test
    fun `fingerprints match the desktop app`() {
        val song = SyncSong(
            customName = "晴天", customArtist = " ", customCoverUrl = "https://example.com/cover.jpg", userLyricOffsetMs = -500
        )
        assertEquals("15a3279c9a1a", SyncSongDetails.fingerprint(song))
        assertEquals("921267d826fc", SyncSongDetails.fingerprint(SyncSong(userLyricOffsetMs = 250)))
        assertEquals("", SyncSongDetails.fingerprint(SyncSong()))
    }

    // 与桌面端 song_details.rs 用同一张表
    @Test
    fun `the side that changed wins`() {
        fun check(own: String, other: String, versions: List<String>, later: Int, remote: Boolean) =
            assertEquals("$own $other $versions $later", remote, SyncSongDetails.takesRemote(own, other, versions, later, own.compareTo(other)))
        // 只有远端改过、只有本机改过，都不看时间
        check("", "b", emptyList(), 1, true)
        check("a", "b", listOf("a"), 1, true)
        check("a", "", emptyList(), -1, false)
        check("b", "a", listOf("a"), -1, false)
        // 两边都改过：先看时间，再按固定的次序
        check("b", "c", listOf("a"), -1, true)
        check("b", "c", listOf("a"), 1, false)
        check("b", "c", listOf("a"), 0, true)
        check("c", "b", listOf("a"), 0, false)
        // 两个样子都轮到过又没有新的改动：按固定的次序，不听本机的
        check("a", "b", listOf("b", "a", "b"), 0, true)
        check("a", "b", listOf("b", "a", "b"), 1, false)
    }

    @Test
    fun `both sides end up with every field of the winner`() {
        val drag = playlist(300, plain)
        val edit = playlist(200, edited)
        assertEquals(edited to edited, agreed(edit, drag))
        assertEquals(edited to edited, agreed(drag, edit))
    }

    // 旧版按整首歌裁决，只有这几项不同时必须和它选出同一个，否则会和旧版来回上传
    @Test
    fun `a tie is decided like in older versions`() {
        val songs = listOf(plain, edited, plain.copy(customName = "new"), plain.copy(customName = "longer title"),
            plain.copy(customArtist = "singer"), plain.copy(customCoverUrl = "https://example.com/a.jpg", customName = "old"),
            plain.copy(userLyricOffsetMs = -5), plain.copy(userLyricOffsetMs = 20))
            .map { it.copy(originalName = null, originalArtist = null, originalCoverUrl = null) }
        for (left in songs) for (right in songs) {
            assertEquals("$left $right", SyncPayloadOrder.songs.compare(left, right), SyncPayloadOrder.details.compare(left, right))
        }
        // 两个歌名来回换过，时间又相同：指纹谁大都不影响，和旧版一样留下排在后面的那个
        val (own, other) = listOf("new", "old").map { playlist(300, plain.copy(customName = it)) }
        assertEquals(other to other, SyncSongDetails.agree(own, other, record("new", "old", "new", "old")))
        assertEquals(other to other, SyncSongDetails.agree(other, own, record("new", "old", "new")))
    }

    // 只去重不合并的新歌单里，同一首歌的两份可能不一样，本机留下的是第一份
    @Test
    fun `the first copy of a song counts`() {
        val copies = listOf(plain, edited)
        assertEquals(emptyMap<String, List<String>>(), SyncSongDetails.record(copies, null))
        val known = SyncSongDetails.record(listOf(edited), null)
        assertEquals("", SyncSongDetails.record(copies, known).values.single().last())
        val local = SyncPlaylist(id = 7, name = "playlist", songs = copies, modifiedAt = 300)
        val (own, other) = SyncSongDetails.agree(local, playlist(200, edited), emptyMap())
        assertEquals(listOf(edited, edited), own.songs)
        assertEquals(listOf(edited), other.songs)
    }

    @Test
    fun `nothing changes without a record or for a song written by an old version`() {
        val local = playlist(200, edited)
        val remote = playlist(300, plain)
        val (own, other) = SyncSongDetails.agree(local, remote, null)
        assertSame(local, own)
        assertSame(remote, other)

        val old = plain.copy(syncMetadataVersion = 0)
        assertEquals(edited to old, agreed(local, playlist(300, old)))
        assertEquals(old to edited, agreed(playlist(200, old), playlist(300, edited)))
    }

    @Test
    fun `only edited songs are recorded and only a few versions are kept`() {
        val untouched = plain.copy(id = 2)
        var details: Map<String, List<String>>? = null
        for (title in listOf("a", "b", "b", "c", "d", "e", "f")) {
            details = SyncSongDetails.record(listOf(plain.copy(customName = title), untouched), details)
        }
        val versions = details!!.values.single()
        assertEquals(listOf("b", "c", "d", "e", "f").map { SyncSongDetails.fingerprint(plain.copy(customName = it)) }, versions)
        assertEquals("", SyncSongDetails.record(listOf(plain), details).values.single().last())
        assertEquals(emptyMap<String, List<String>>(), SyncSongDetails.record(listOf(untouched), details))
        // 检查点里不留可读的专辑名和媒体地址
        assertFalse(details.keys.single().contains("netease"))
    }

    @Test
    fun `only what both sides share is confirmed`() {
        val sent = plain.copy(customName = "sent")
        val pending = plain.copy(id = 2, customName = "pending")
        val elsewhere = pending.copy(customName = "elsewhere")
        val known = SyncSongDetails.record(listOf(plain.copy(customName = "before"), pending.copy(customName = "before")), null)

        val confirmed = SyncSongDetails.confirm(known, listOf(sent, pending), listOf(sent, elsewhere))
        val (first, second) = known.keys.toList()
        assertEquals(known.getValue(first) + SyncSongDetails.fingerprint(sent), confirmed[first])
        assertEquals(known[second], confirmed[second])

        val unknown = SyncSongDetails.confirm(null, listOf(sent, pending), listOf(sent, elsewhere))
        assertEquals(listOf(SyncSongDetails.fingerprint(sent)), unknown[first])
        assertEquals(listOf("?"), unknown[second])

        val cleared = SyncSongDetails.confirm(known, listOf(plain), listOf(plain))
        assertEquals("", cleared.getValue(first).last())
    }

    // 远端是本机上传过的样子时听本机的，歌单时间一样、两个样子又都轮到过也不例外；与桌面端用同一组情形
    @Test
    fun `a value that was sent never beats a later edit`() {
        val known = record("title", "", "title", "")
        val uploaded = listOf(plain.copy(customName = "title"))
        val sent = SyncSongDetails.publishing(known, null, uploaded, uploaded)
        for (title in listOf("", "zzz")) for (remoteTime in listOf(200L, 300L, 400L)) {
            val local = playlist(300, plain.copy(customName = title))
            val (own, other) = SyncSongDetails.agree(local, playlist(remoteTime, uploaded.single()), known, sent)
            assertEquals("$title $remoteTime", listOf(title, title), listOf(own, other).map { it.songs.single().customName })
        }
    }

    // 与桌面端 song_details.rs 用同一组情形
    @Test
    fun `only new values are noted before an upload`() {
        val sent = plain.copy(customName = "sent")
        val elsewhere = plain.copy(id = 2, customName = "elsewhere")
        val pending = plain.copy(id = 2, customName = "pending")
        val known = record("before")
        val key = known.keys.single()

        val noted = SyncSongDetails.publishing(known, null, listOf(sent, pending), listOf(sent, elsewhere))
        assertEquals(mapOf(key to listOf(SyncSongDetails.fingerprint(sent))), noted)
        // 再试一次还是同一个歌名，或者改回了上次同步后的样子，记下的都不变
        for (title in listOf("sent", "before")) {
            val again = listOf(plain.copy(customName = title))
            assertEquals(noted, SyncSongDetails.publishing(known, noted, again, again))
        }
        val cleared = SyncSongDetails.publishing(known, noted, listOf(plain), listOf(plain))
        assertEquals(listOf(SyncSongDetails.fingerprint(sent), ""), cleared?.get(key))
        assertEquals(null, SyncSongDetails.publishing(null, null, listOf(sent), listOf(sent)))
    }

    private fun record(vararg titles: String): Map<String, List<String>> {
        var details: Map<String, List<String>>? = null
        for (title in titles) details = SyncSongDetails.record(listOf(plain.copy(customName = title)), details)
        return details.orEmpty()
    }

    private fun agreed(local: SyncPlaylist, remote: SyncPlaylist): Pair<SyncSong, SyncSong> {
        val (own, other) = SyncSongDetails.agree(local, remote, emptyMap())
        return own.songs.single() to other.songs.single()
    }

    private fun playlist(modifiedAt: Long, song: SyncSong) = SyncPlaylist(id = 7, name = "playlist", songs = listOf(song), modifiedAt = modifiedAt)
}
