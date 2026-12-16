package moe.ouom.neriplayer.platform.playlistimport

import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistImportClientSourcesTest {
    private val video = VideoBasicInfo(
        aid = 170001L,
        bvid = "BV1xx411c7mD",
        title = "周杰伦演唱会合集",
        coverUrl = "https://i0.hdslb.com/bfs/archive/a.jpg",
        desc = "",
        durationSec = 600,
        ownerMid = 1L,
        ownerName = "音乐搬运",
        ownerFace = "",
        stats = VideoStats(0, 0, 0, 0, 0, 0, 0),
        pages = listOf(
            VideoPage(cid = 11L, page = 1, part = "晴天", durationSec = 270, width = 1920, height = 1080),
            VideoPage(cid = 22L, page = 2, part = "稻香", durationSec = 223, width = 1920, height = 1080)
        )
    )

    @Test
    fun `a shared part becomes that part's song`() {
        val second = video.toImportSong("BV1xx411c7mD", page = 2)

        assertEquals("稻香", second.name)
        assertEquals(buildBiliSongAlbum(cid = 22L, bvid = "BV1xx411c7mD"), second.album)
        assertEquals("22", second.subAudioId)
        assertEquals(223_000L, second.durationMs)
        assertEquals(170001L, second.id)
    }

    @Test
    fun `no part or an unknown part falls back to the whole video`() {
        listOf(null, 9).forEach { page ->
            val whole = video.toImportSong("BV1xx411c7mD", page)

            assertEquals("周杰伦演唱会合集", whole.name)
            assertEquals(buildBiliSongAlbum(bvid = "BV1xx411c7mD"), whole.album)
            assertNull(whole.subAudioId)
            assertEquals(600_000L, whole.durationMs)
        }
    }
}
