package moe.ouom.neriplayer.ui.screen.mod.place

import moe.ouom.neriplayer.core.mod.source.toFavorite
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalAlbumTrack
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemType
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_BILI_ARTIST
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_NETEASE_ARTIST
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylistKind
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 应用里的歌单、专辑和歌手，交给模组时是什么样子 */
class ModSubjectsTest {
    private val song = SongItem(1, "晴天", "周杰伦", "叶惠美", 0, 1, null)

    private fun ModSubject.Collection?.short() = this?.let { "$platform $kind $id" }

    private fun bili(kind: BiliPlaylistKind) = BiliPlaylist(30, 3, 8, "列表", 5, "", kind, "up")

    private fun usage(source: String, subtype: String? = null, browseId: String? = null, playlistId: String? = null) =
        UsageEntry(7, "名字", "https://a.com/1.jpg", 9, source, 0, 1, subtype = subtype, browseId = browseId, playlistId = playlistId)

    private fun favorite(source: String, browseId: String? = null, playlistId: String? = null) =
        FavoritePlaylist(4, "收藏", null, 1, source, browseId, playlistId, songs = emptyList())

    @Test
    fun everyPlatformKeepsItsOwnNumbers() {
        val found = listOf(
            PlaylistSummary(1, "歌单", "", 0, 3).modSubject(), AlbumSummary(2, "专辑", "", 10).modSubject(), NeteaseArtistSummary(3, "歌手").modSubject(),
            neteaseCollectionSubject(4, album = false, "", null, null), neteaseCollectionSubject(4, album = true, "", null, null),
            bili(BiliPlaylistKind.CREATED_FAVORITE).modSubject(), bili(BiliPlaylistKind.COLLECTION).modSubject(), bili(BiliPlaylistKind.SERIES).modSubject(),
            BiliUploaderSummary(5, "up").modSubject(), YouTubeMusicCreatorSummary("UC1", "singer", "", "").modSubject(),
            LocalPlaylist(6, "我的").modSubject("我的歌单"), ModPlaylist("a.b", "x", "模组歌单").modSubject()
        )
        assertEquals(
            listOf(
                "netease playlist 1", "netease album 2", "netease artist 3", "netease playlist 4", "netease album 4",
                "bilibili playlist 30", "bilibili playlist season:30", "bilibili playlist series:30", "bilibili artist 5", "youtube artist UC1",
                "local playlist 6", "a.b playlist x"
            ),
            found.map { it.short() }
        )
        assertEquals("the name on the screen is what the mod sees", "我的歌单", found[10]?.title)
        assertNull("its number is the number of the account", bili(BiliPlaylistKind.WATCH_LATER).modSubject())
    }

    @Test
    fun youTubeAlbumsAreRecognisedLikeWhenOpeningThem() {
        fun of(browseId: String, playlistId: String) = YouTubeMusicPlaylist(browseId, playlistId, "t", "", "").modSubject()
        assertEquals("youtube playlist PL1", of("VLPL1", "PL1").short())
        assertEquals("youtube playlist PL2", of("VLPL2", "").short())
        assertEquals("youtube album OLAK5uy_1", of("MPREb_1", "OLAK5uy_1").short())
        assertNull("an unknown count is left out", of("VLPL1", "PL1").songCount)
        val item = YouTubeMusicCreatorItem(YouTubeMusicCreatorItemType.Album, "专辑", "", "", browseId = "MPREb_1", playlistId = "OLAK5uy_1")
        assertEquals("youtube album OLAK5uy_1", item.modSubject().short())
        assertEquals("youtube artist UC2", item.copy(type = YouTubeMusicCreatorItemType.Creator, browseId = "UC2").modSubject().short())
        assertNull(item.copy(type = YouTubeMusicCreatorItemType.Song, videoId = "v").modSubject())
        assertNull(item.copy(type = YouTubeMusicCreatorItemType.Video, videoId = "v").modSubject())
    }

    @Test
    fun whatHasNoPublicNumberOnlyGetsAMarkToRecogniseIt() {
        val album = LocalAlbumSummary("/music/secret|叶惠美", "叶惠美", "周杰伦", false, 2003, listOf(LocalAlbumTrack(song, 1, 1))).modSubject()
        assertEquals("local" to 1, album.platform to album.songCount)
        val server = ServerAlbum("home", "al-1", "叶惠美", "周杰伦", "https://home/cover?t=token", 11).modSubject()
        val artist = ServerArtist("home", "ar-1", "周杰伦", null, 3).modSubject()
        for (subject in listOf(album, server, artist, LocalArtistSummary("周杰伦", listOf(song)).modSubject())) {
            assertEquals(24, subject.id.length)
            assertFalse(subject.toString(), listOf("secret", "token", "al-1", "ar-1", "home").any { it in "$subject" })
        }
        assertEquals("the same one is recognised again", server, ServerAlbum("home", "al-1", "叶惠美", "周杰伦", null, 11).modSubject())
        assertNotEquals(server.id, ServerAlbum("other", "al-1", "叶惠美", "周杰伦", null, 11).modSubject().id)
    }

    @Test
    fun serverCollectionsThatAreNoAlbumsLookLikePlaylists() {
        val subjects = ServerCollectionKind.entries.map { ServerAlbum("home", "same", "名字", "", null, 1, it).modSubject() }
        assertEquals(listOf("album", "playlist", "playlist", "playlist"), subjects.map { it.kind })
        assertEquals("one ID in two lists is not one thing", subjects.size, subjects.map { it.id }.toSet().size)
    }

    @Test
    fun savedThingsAreTheSameAsOnTheirPlatform() {
        assertEquals("netease playlist 4", favorite("netease").modSubject().short())
        assertEquals("netease album 4", favorite("neteaseAlbum").modSubject().short())
        assertEquals("netease artist 4", favorite(FAVORITE_SOURCE_NETEASE_ARTIST).modSubject().short())
        assertEquals("bilibili artist 4", favorite(FAVORITE_SOURCE_BILI_ARTIST).modSubject().short())
        assertEquals("youtube album OLAK5uy_1", favorite("youtubeMusic", "MPREb_1", "OLAK5uy_1").modSubject().short())
        assertEquals("youtube playlist PL1", favorite("youtubeMusic", "VLPL1").modSubject().short())
        assertNull(favorite("something new").modSubject())
    }

    @Test
    fun whatIsSavedFromAModStaysOnThatPlatform() {
        val album = ModTarget("a.b", ModTargetKind.Album, "x9", "专辑", "歌手", "https://a.com/1.jpg", 10)
        val subject = ModSubject.Collection(ModSubject.ALBUM, "a.b", "x9", "专辑", "https://a.com/1.jpg", "歌手", 10)
        assertEquals(subject, album.modSubject())
        assertEquals("saved, and still the same one", subject, album.toFavorite().modSubject())
        assertEquals("a.b artist x9", album.copy(kind = ModTargetKind.Artist).toFavorite().modSubject().short())
        assertNull("a song has its own menu", album.copy(kind = ModTargetKind.Song).modSubject())
    }

    @Test
    fun theOnesPlayedBeforeAreRecognisedByWhereTheyCameFrom() {
        val found = listOf(
            usage("local"), usage("netease"), usage("neteaseAlbum"), usage("bili"), usage("bili", BiliPlaylistKind.SERIES.name),
            usage("youtubeMusic", browseId = "MPREb_1", playlistId = "OLAK5uy_1"), usage("bili", BiliPlaylistKind.WATCH_LATER.name), usage("new")
        ).map { it.modSubject("显示的名字") }
        assertEquals(
            listOf(
                "local playlist 7", "netease playlist 7", "netease album 7", "bilibili playlist 7", "bilibili playlist series:7",
                "youtube album OLAK5uy_1", null, null
            ),
            found.map { it.short() }
        )
        assertEquals("显示的名字", found.first()?.title)
        assertEquals("a singer goes by the name of the songs", localArtistSubject("名字", 9), usage("localArtist").modSubject("别的"))
    }
}
