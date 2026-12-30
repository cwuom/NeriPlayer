package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliPlaylistSelectionTest {
    private val first = video(1L, bvid = "")
    private val second = video(2L, bvid = "")
    private val third = video(3L, bvid = "BV3")
    private val videos = listOf(first, second, third)

    @Test
    fun `selecting everything a search found leaves out hidden videos that have no BV number either`() {
        val found = biliVideoKeys(listOf(second))

        val selected = toggleDisplayedSongSelection(emptySet(), found)

        assertEquals(1, selected.size)
        assertEquals(listOf(second), selectedBiliVideos(videos, selected))
        assertTrue(areDisplayedSongKeysSelected(selected, found))
    }

    @Test
    fun `choosing one video without a BV number does not count as choosing them all`() {
        val selected = biliVideoKeys(listOf(first))

        assertFalse(areDisplayedSongKeysSelected(selected, biliVideoKeys(listOf(first, second))))
        assertEquals(listOf(first), selectedBiliVideos(videos, selected))
    }

    @Test
    fun `selecting all without a search takes every video in the order of the page`() {
        val selected = toggleDisplayedSongSelection(emptySet(), biliVideoKeys(videos))

        assertEquals(3, selected.size)
        assertEquals(videos, selectedBiliVideos(videos, selected))
    }

    private fun video(id: Long, bvid: String) =
        BiliVideoItem(id = id, bvid = bvid, title = "Video $id", uploader = "Uploader", coverUrl = "", durationSec = 60)
}
