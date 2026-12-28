package moe.ouom.neriplayer.ui.bigscreen.shell

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.bilibili.video.VideoPage
import moe.ouom.neriplayer.data.model.bilibili.video.VideoStats
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BigPartLookupTest {
    private val answers = List(2) { CompletableDeferred<VideoBasicInfo?>() }
    private var controls = 0L
    private val lookup = BigPartLookup(TestScope(UnconfinedTestDispatcher()), { controls }) { answers[it.id.toInt()].await() }
    private val events = mutableListOf<String>()

    private fun click(id: Int) = lookup.start(
        BiliVideoItem(id.toLong(), "BV$id", "Video $id", "Uploader", 1L, "", 60), onParts = { events += "parts $id" }, playWhole = { events += "play $id" }
    )

    private fun info(parts: Int) = VideoBasicInfo(
        aid = 1L, bvid = "BV1", title = "Video", coverUrl = "", desc = "", durationSec = 60, ownerMid = 1L, ownerName = "Uploader", ownerFace = "",
        stats = VideoStats(0L, 0L, 0L, 0L, 0L, 0L, 0L),
        pages = List(parts) { VideoPage(cid = it.toLong(), page = it + 1, part = "Part $it", durationSec = 60, width = 0, height = 0) }
    )

    @Test
    fun `a video in several parts asks and any other one just plays`() {
        click(0)
        answers[0].complete(info(parts = 3))
        click(1)
        answers[1].complete(info(parts = 1))
        assertEquals(listOf("parts 0", "play 1"), events)
    }

    @Test
    fun `a video whose parts cannot be read still plays`() {
        click(0)
        answers[0].complete(null)
        assertEquals(listOf("play 0"), events)
    }

    @Test
    fun `playing something else drops the answer that comes later`() {
        click(0)
        lookup.cancel()
        answers[0].complete(info(parts = 3))
        assertEquals(emptyList<String>(), events)
    }

    /** 媒体键、车机和模组换歌不经过界面，不会来取消查询 */
    @Test
    fun `a song started elsewhere is not replaced by the late answer`() {
        click(0)
        controls++
        answers[0].complete(info(parts = 1))
        click(1)
        answers[1].complete(info(parts = 1))
        assertEquals(listOf("play 1"), events)
    }

    @Test
    fun `only the last video clicked counts`() {
        click(0)
        click(1)
        answers.forEach { it.complete(info(parts = 1)) }
        assertEquals(listOf("play 1"), events)
    }
}
