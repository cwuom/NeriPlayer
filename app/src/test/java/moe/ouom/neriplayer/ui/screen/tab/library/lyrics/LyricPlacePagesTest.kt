package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricPlacePagesTest {
    private val opened = mutableListOf<Any>()
    private val pages = LyricPlacePages(
        local = { opened += it.id },
        neteasePlaylist = { opened += it },
        neteaseAlbum = { opened += it },
        youTubeMusic = { opened += it },
        bili = { opened += it.mediaId }
    )

    @Test
    fun `a local playlist opens only while it exists`() {
        val place = LyricPlace("常听", LyricPlace.LOCAL, 5L)

        pages.opening(place, listOf(LocalPlaylist(id = 5L, name = "常听")), favorite = null)?.invoke()

        assertEquals(listOf<Any>(5L), opened)
        assertNull(pages.opening(place, emptyList(), favorite = null))
    }

    @Test
    fun `every kind of saved playlist opens its own page`() {
        listOf("netease", "neteaseAlbum", "bili").forEach { source ->
            pages.opening(LyricPlace("旧名字", source, 7L), emptyList(), favorite(source))?.invoke()
        }
        pages.opening(LyricPlace("旧名字", "youtubeMusic", 7L), emptyList(), favorite("youtubeMusic").copy(playlistId = "PL1"))?.invoke()

        assertEquals(
            listOf(
                PlaylistSummary(7L, "收藏", "cover", 0L, 3), AlbumSummary(7L, "收藏", "cover", 3), 7L,
                YouTubeMusicPlaylist("VLPL1", "PL1", "收藏", "", "cover", 3)
            ),
            opened
        )
    }

    @Test
    fun `an account playlist that was only cached opens by its id`() {
        pages.opening(LyricPlace("云端", LyricPlace.NETEASE, 9L), emptyList(), favorite = null)?.invoke()
        assertEquals(listOf<Any>(PlaylistSummary(9L, "云端", "", 0L, 0)), opened)
    }

    @Test
    fun `places without a page give nothing to open`() {
        assertNull(pages.opening(LyricPlace("最近播放"), emptyList(), favorite = null))
        assertNull("the favorite was removed", pages.opening(LyricPlace("专辑", "neteaseAlbum", 7L), emptyList(), favorite = null))
        assertNull(pages.opening(LyricPlace("油管", "youtubeMusic", 7L), emptyList(), favorite("youtubeMusic")))
    }

    private fun favorite(source: String) =
        FavoritePlaylist(id = 7L, name = "收藏", coverUrl = "cover", trackCount = 3, source = source, songs = emptyList())
}
