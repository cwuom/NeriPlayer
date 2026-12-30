package moe.ouom.neriplayer.ui.screen.host

import androidx.compose.runtime.saveable.SaverScope
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 从「继续播放」点开卡片后，在它的页面里点了播放才排到最前 */
class HomeContinueCardTest {
    private val calls = mutableListOf<String>()
    private val playback = HomePagePlayback(
        beforePlay = { calls += "card" },
        playSongs = { songs, index, route -> calls += "${songs[index].name} $route" },
        playVideos = { videos, index, route -> calls += "${videos[index].title} $route" },
        playParts = { video, index, cover, route -> calls += "${video.title} $index $cover $route" }
    )

    private val parts = VideoBasicInfo(
        aid = 3L, bvid = "BV3", title = "Parts", coverUrl = "", desc = "", durationSec = 1, ownerMid = 1L, ownerName = "", ownerFace = "",
        stats = VideoStats(view = 0L, danmaku = 0L, reply = 0L, favorite = 0L, coin = 0L, share = 0L, like = 0L), pages = emptyList()
    )

    @Test
    fun `every way to start playing tells the card first`() {
        val song = SongItem(1L, "Song", "Artist", "Album", 1L, 1_000L, null)
        playback.songs(listOf(song), 0, "playlist/1")
        playback.songs(listOf(song), 0)
        playback.videos(listOf(BiliVideoItem(id = 2L, bvid = "BV2", title = "Video", uploader = "Uploader", coverUrl = "", durationSec = 1)), 0, "bili/2")
        playback.parts(parts, 3, "cover", null)

        assertEquals(
            listOf("card", "Song playlist/1", "card", "Song null", "card", "Video bili/2", "card", "Parts 3 cover null"),
            calls
        )
    }

    @Test
    fun `the opened card is remembered while the tab is away`() {
        val opened = listOf(ContinueCard(7L, "netease", null), ContinueCard(-3L, "bili", "COLLECTION"))
        assertEquals(opened, opened.map(::savedAndRestored))
        assertNull(savedAndRestored(null))
    }

    private fun savedAndRestored(card: ContinueCard?): ContinueCard? {
        val saved = with(continueCardSaver) { SaverScope { true }.save(card) } ?: return null
        return continueCardSaver.restore(saved)
    }
}
