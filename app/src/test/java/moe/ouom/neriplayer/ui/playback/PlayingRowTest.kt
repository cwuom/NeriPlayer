package moe.ouom.neriplayer.ui.playback

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayingRowTest {
    private val online = SongItem(
        id = 7L, name = "Track", artist = "Artist", album = "NeteaseAlbum", albumId = 0L, durationMs = 60_000L,
        coverUrl = null, channelId = "netease", audioId = "7"
    )
    private val downloaded = online.copy(localFilePath = "/music/seven.flac", sourceStableKey = "7|netease|")
    private val other = online.copy(id = 8L, audioId = "8")

    private val wholeVideo = SongItem(
        id = VIDEO, name = "Video", artist = "Uploader", album = "Bilibili||$BVID", albumId = 0L, durationMs = 60_000L,
        coverUrl = null, channelId = "bilibili", audioId = VIDEO.toString()
    )

    /** 桌面版同步来的歌只有 BV 号，id 是另外算出来的 */
    private val desktopVideo = wholeVideo.copy(id = 3_078_922_585_826_408_280L, album = "", audioId = BVID)

    private fun part(cid: Long) = wholeVideo.copy(name = "Part $cid", album = "Bilibili|$cid|$BVID", subAudioId = "$cid")

    private fun desktopPart(cid: Long) = desktopVideo.copy(id = 1_537_624_942_919_497_847L, subAudioId = "$cid")

    private fun lit(playing: SongItem?, vararg rows: SongItem): List<Int> {
        val list = rows.toList()
        val row = list.playingRowOf(playing) ?: return emptyList()
        return list.indices.filter { row.isSameCopyAs(list[it]) }
    }

    @Test
    fun `only the copy that is playing is marked`() {
        assertEquals("both rows are the same song", online.identity(), downloaded.identity())

        assertEquals(listOf(1), lit(downloaded, online, downloaded, other))
        assertEquals(listOf(1), lit(online, downloaded, online, other))
    }

    /** 起播后把专辑名补全了，列表里还是原来的 */
    @Test
    fun `the downloaded copy keeps its mark when its album is corrected`() {
        assertEquals(listOf(1), lit(downloaded.copy(album = "Album"), online, downloaded))
        assertEquals(listOf(1), lit(online.copy(album = "Album"), downloaded, online))
    }

    /** 扫描后才读出这个文件是从哪里下载的 */
    @Test
    fun `a file keeps its mark when its source becomes known`() {
        val scanned = downloaded.copy(album = "__local_files__", channelId = "local", audioId = null, sourceStableKey = null)
        assertNotEquals(scanned.identity(), downloaded.identity())

        assertEquals(listOf(1), lit(downloaded, online, scanned))
    }

    /** 只有系统给的地址，读过文件以后才知道路径，编号也跟着换了 */
    @Test
    fun `a scanned file keeps its mark when its path becomes known`() {
        val scanned = online.copy(
            id = 42L, album = "__local_files__", channelId = "local", audioId = "42", mediaUri = "content://media/external/audio/media/42"
        )
        val read = scanned.copy(id = 43L, audioId = "43", localFilePath = "/music/read.flac")
        assertNotEquals(scanned.identity(), read.identity())

        assertEquals(listOf(1), lit(read, other, scanned))
        assertEquals(scanned, listOf(other, scanned).playingCopyOf(read))
    }

    @Test
    fun `a file keeps its mark when its address is written another way`() {
        val listed = online.copy(id = 42L, album = "__local_files__", channelId = "local", audioId = null, mediaUri = "file:///music/track.flac")
        val read = listed.copy(id = 43L, mediaUri = "/music/track.flac", localFilePath = "/music/track.flac")

        assertEquals(listed, listOf(other, listed).playingCopyOf(read))
    }

    /** 删掉第一 P 再下载第二 P，文件名可能一样 */
    @Test
    fun `a file name taken over by another part does not mark the old part`() {
        fun file(cid: Long) = part(cid).copy(localFilePath = "/music/video.m4a", sourceStableKey = "$cid|bilibili|")

        assertEquals(emptyList<Int>(), lit(file(102L), file(101L)))
        assertEquals(listOf(1), lit(file(102L), file(101L), file(102L).copy(localFilePath = null)))
    }

    /** 重启后恢复的队列里没有来源标记，只剩平台和编号 */
    @Test
    fun `a downloaded song from a restored queue still finds its row`() {
        val restored = downloaded.copy(sourceStableKey = null)
        assertNotEquals(restored.identity(), online.identity())

        assertEquals(listOf(1), lit(restored, other, online))
        assertEquals(listOf(1), lit(restored, online, downloaded))

        val restoredPart = part(102L).copy(localFilePath = "/music/video.m4a")
        val oldPart = part(101L).copy(localFilePath = "/music/video.m4a", sourceStableKey = part(101L).stableKey())
        assertEquals(listOf(1), lit(restoredPart, oldPart, part(102L)))
    }

    @Test
    fun `a moved file is found by its source record`() {
        val file = online.copy(album = "__local_files__", channelId = "local", audioId = "audio-5", mediaUri = "content://tree-a/song.mp3")

        assertEquals(listOf(1), lit(file.copy(id = 9L, mediaUri = "content://tree-b/song.mp3"), other, file))
    }

    /** 同步和备份里没有链接的歌，链接可能是空字符串 */
    @Test
    fun `songs without a link are not taken for each other`() {
        val listed = other.copy(mediaUri = "")

        assertEquals(emptyList<Int>(), lit(online.copy(mediaUri = ""), listed))
        assertEquals(emptyList<Int>(), lit(downloaded.copy(mediaUri = ""), listed))
    }

    @Test
    fun `a copy that is not listed marks another row of the same song`() {
        val moved = downloaded.copy(localFilePath = "/music/moved/seven.flac")

        assertEquals(listOf(1), lit(moved, other, downloaded, online))
        assertEquals(listOf(2), lit(moved, other, online, downloaded))
        assertEquals(listOf(1), lit(moved, other, online))
        assertEquals(emptyList<Int>(), lit(moved, other))
        assertEquals(emptyList<Int>(), lit(null, online))
    }

    @Test
    fun `a song listed twice keeps both marks`() = assertEquals(listOf(0, 2), lit(online, online, other, online))

    @Test
    fun `a playing part marks the whole video only when the part is not listed`() {
        assertEquals(listOf(2), lit(part(102L), other, part(101L), wholeVideo))
        assertEquals(listOf(1), lit(part(102L), wholeVideo, part(102L)))
        assertEquals(emptyList<Int>(), lit(part(102L), part(101L), other))
    }

    @Test
    fun `videos saved by the desktop are recognized by their real number`() {
        assertNotEquals(part(102L).identity(), desktopPart(102L).identity())

        assertEquals(listOf(0), lit(part(102L), desktopVideo))
        assertEquals(listOf(1), lit(part(102L), wholeVideo, desktopPart(102L)))
        assertEquals(listOf(1), lit(desktopPart(102L), wholeVideo, part(102L)))
        assertEquals(listOf(0), lit(desktopVideo, wholeVideo))
    }

    @Test
    fun `a video saved on both sides is marked once`() {
        assertEquals(listOf(0), lit(part(102L), desktopVideo, wholeVideo))
        assertEquals(listOf(0), lit(part(102L), wholeVideo, desktopVideo))
    }

    /** 下载下来的只有第一段 */
    @Test
    fun `a playing part leaves a downloaded video and other platforms alone`() {
        assertEquals(emptyList<Int>(), lit(part(102L), wholeVideo.copy(localFilePath = "/music/first.m4a"), online.copy(id = VIDEO)))
    }

    /** 下载过的分 P 加进歌单后专辑都写成 bilibili，编号也相同，只有分 P 不同 */
    @Test
    fun `parts that share every other field are told apart`() {
        val first = part(101L).copy(album = "bilibili")
        val second = part(102L).copy(album = "bilibili")

        assertEquals(listOf(1), lit(second, first, second))
        assertEquals(emptyList<Int>(), lit(second, first))
    }

    @Test
    fun `playing the whole video never marks a single part`() {
        assertEquals(listOf(1), lit(wholeVideo, part(101L), wholeVideo))
        assertNull(listOf(part(101L)).playingRowOf(wholeVideo))
    }

    /** 旧版的数字编号是视频编号乘一万再加分 P 序号，下载记录还会把它当成来源编号存下来 */
    @Test
    fun `legacy parts are recognized by the BV id in their album`() {
        val legacy = part(102L).copy(id = VIDEO * 10_000L + 2L, audioId = null)

        assertEquals(listOf(0), lit(legacy, wholeVideo))
        assertEquals(listOf(0), lit(legacy.copy(audioId = legacy.id.toString()), wholeVideo))
    }

    private companion object {
        const val BVID = "BV1uVRiBXETe"
        const val VIDEO = 116_516_876_124_856L
    }
}
