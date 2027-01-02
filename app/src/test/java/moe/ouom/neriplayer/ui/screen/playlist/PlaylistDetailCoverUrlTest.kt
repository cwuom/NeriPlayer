package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistDetailCoverUrlTest {
    @Test
    fun `header cover wins when present`() {
        assertEquals(
            "https://example.com/header.jpg",
            resolvePlaylistDetailCoverUrl(
                headerCoverUrl = "https://example.com/header.jpg",
                fallbackCoverUrl = "https://example.com/fallback.jpg"
            )
        )
    }

    @Test
    fun `fallback cover is used when header cover is blank`() {
        assertEquals(
            "https://example.com/fallback.jpg",
            resolvePlaylistDetailCoverUrl(
                headerCoverUrl = "   ",
                fallbackCoverUrl = "https://example.com/fallback.jpg"
            )
        )
    }

    @Test
    fun `fallback cover is used when header cover is null`() {
        assertEquals(
            "https://example.com/fallback.jpg",
            resolvePlaylistDetailCoverUrl(
                headerCoverUrl = null,
                fallbackCoverUrl = "https://example.com/fallback.jpg"
            )
        )
    }

    @Test
    fun `blank values resolve to null`() {
        assertEquals(
            null,
            resolvePlaylistDetailCoverUrl(
                headerCoverUrl = " ",
                fallbackCoverUrl = "\t"
            )
        )
    }

    @Test
    fun `netease http cover is canonicalized before display`() {
        assertEquals(
            "https://p1.music.126.net/cover.jpg?param=140y140",
            resolvePlaylistDetailCoverUrl(
                headerCoverUrl = "http://p1.music.126.net/cover.jpg?param=140y140",
                fallbackCoverUrl = null
            )
        )
    }

    @Test
    fun `stale playlist header does not match another route`() {
        val header = NeteaseCollectionHeader(
            id = 12L,
            isAlbum = false,
            name = "Playlist",
            coverUrl = "https://example.com/cover.jpg",
            playCount = 0L,
            trackCount = 0
        )

        assertTrue(isNeteaseCollectionHeaderForRoute(header, 12L, "netease"))
        assertFalse(isNeteaseCollectionHeaderForRoute(header, 12L, "neteaseAlbum"))
        assertFalse(isNeteaseCollectionHeaderForRoute(header, 13L, "netease"))
    }

    @Test
    fun `only the liked playlist of this account counts as its own`() {
        fun isOwn(owner: Long?, account: Long?, name: String = "小明喜欢的音乐") = isOwnNeteaseLikedPlaylist(
            NeteaseCollectionHeader(
                id = 12L, isAlbum = false, name = name, coverUrl = "", playCount = 0L, trackCount = 0, likedSongsOf = owner
            ),
            account
        )

        assertTrue(isOwn(owner = 9L, account = 9L))
        assertFalse("somebody else's", isOwn(owner = 8L, account = 9L))
        assertTrue("account not read yet", isOwn(owner = 9L, account = null))
        assertFalse("signed out", isOwn(owner = 9L, account = 0L))
        assertFalse("signed out, cached", isOwn(owner = null, account = 0L))
        // 自己建的歌单也能取这样的名字
        assertFalse("ordinary playlist", isOwn(owner = 0L, account = 9L))
        assertFalse("ordinary playlist", isOwn(owner = 0L, account = null))
        // 只有缓存时不知道主人，先看名字
        assertTrue("cached", isOwn(owner = null, account = 9L))
        assertFalse("cached", isOwn(owner = null, account = 9L, name = "跑步歌单"))
        assertFalse("nothing loaded", isOwnNeteaseLikedPlaylist(null, 9L))
    }
}
