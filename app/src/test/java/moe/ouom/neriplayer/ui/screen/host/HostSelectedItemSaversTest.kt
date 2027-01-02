package moe.ouom.neriplayer.ui.screen.host

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.util.toSaveMap
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastCategorySource
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylistKind
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomePlaylistSource
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseHomeSongSource
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostSelectedItemSaversTest {

    private val playlist = PlaylistSummary(id = 7L, name = "Daily", picUrl = "pic", playCount = 3L, trackCount = 12)
    private val album = AlbumSummary(id = 8L, name = "Album", picUrl = "album-pic", size = 9)
    private val bili = BiliPlaylist(
        mediaId = 1L,
        fid = 2L,
        mid = 3L,
        title = "Fav",
        count = 4,
        coverUrl = "cover",
        kind = BiliPlaylistKind.COLLECTION,
        subtitle = "sub"
    )
    private val youtube = YouTubeMusicPlaylist(
        browseId = "VLPL1",
        playlistId = "PL1",
        title = "Mix",
        subtitle = "Playlist",
        coverUrl = "yt-cover",
        trackCount = 5
    )
    private val artist = NeteaseArtistSummary(id = 42L, name = "Artist")
    private val category = PodcastCategorySource(NeteasePodcastCategory(3L, "Stories"))
    private val podcast = NeteasePodcastRadio(77L, "Podcast", "podcast-cover", "Host", programCount = 9)

    @Test
    fun `library saver round trips every selected item type`() {
        val items = listOf(
            null,
            LibrarySelectedItem.Local(playlistId = 11L),
            LibrarySelectedItem.LocalArtist(artistName = "Local Artist"),
            LibrarySelectedItem.LocalImport,
            LibrarySelectedItem.RoamingMix(feeling = "CALM", scene = null, kinds = emptyList(), sources = emptyList()),
            LibrarySelectedItem.RoamingMix(feeling = null, scene = "STUDY", kinds = listOf("instrumental", "genre:流行"), sources = listOf("local:1", "saved:netease:2")),
            LibrarySelectedItem.ServerAlbum("server-a", "album / 中文", "Album", "Artist", "opaque-cover", 12),
            LibrarySelectedItem.ServerArtist("server-a", "artist / 中文", "Artist", "opaque-cover", 3),
            LibrarySelectedItem.ServerArtist("server-a", "artist / 中文", "Artist", null, 3, "last-song-cover"),
            LibrarySelectedItem.Hot(monthly = true),
            LibrarySelectedItem.Netease(playlist),
            LibrarySelectedItem.NeteaseAlbum(album),
            LibrarySelectedItem.NeteaseCloud,
            LibrarySelectedItem.NeteasePodcast(podcast),
            LibrarySelectedItem.NeteaseArtist(artist),
            LibrarySelectedItem.NeteaseArtistAlbum(artist, album),
            LibrarySelectedItem.Bili(bili),
            LibrarySelectedItem.YouTubeMusic(youtube),
            LibrarySelectedItem.BiliUploader(BiliUploaderSummary(mid = 99L, name = "Up", avatarUrl = "avatar")),
            LibrarySelectedItem.YouTubeCreator(
                browseId = "UC1",
                title = "Creator",
                subtitle = "Artist",
                coverUrl = "creator-cover"
            )
        )

        items.forEach { item -> assertEquals(item, roundTrip(librarySelectedItemSaver, item)) }
    }

    @Test
    fun `library saver keeps the persisted key layout`() {
        assertEquals(
            mapOf("type" to "neteaseArtist", "artistId" to 42L, "artistName" to "Artist"),
            LibrarySelectedItem.NeteaseArtist(artist).saveState()
        )
        assertEquals(
            mapOf("type" to "biliArtist", "mid" to 99L, "name" to "Up", "avatar" to ""),
            LibrarySelectedItem.BiliUploader(BiliUploaderSummary(mid = 99L, name = "Up")).saveState()
        )
        assertEquals(
            mapOf("type" to "hot", "monthly" to false),
            LibrarySelectedItem.Hot(monthly = false).saveState()
        )
        assertEquals(
            mapOf("type" to "neteaseCloud"),
            LibrarySelectedItem.NeteaseCloud.saveState()
        )
        assertEquals(
            mapOf("type" to "serverAlbum", "profileId" to "server-a", "albumId" to "album / 中文",
                "name" to "Album", "artist" to "Artist", "coverUrl" to null, "songCount" to 12),
            LibrarySelectedItem.ServerAlbum("server-a", "album / 中文", "Album", "Artist", null, 12).saveState()
        )
        val playlist = LibrarySelectedItem.ServerAlbum("server-a", "list / 中文", "List", "Owner", null, 12, kind = ServerCollectionKind.PLAYLIST)
        assertEquals("PLAYLIST", playlist.saveState()["kind"])
        assertEquals(playlist, restore(librarySelectedItemSaver, playlist.saveState()))
        assertEquals(playlist, LibrarySelectedItem.ServerAlbum(playlist.summary()))
        assertEquals(
            mapOf("type" to "serverArtist", "profileId" to "server-a", "artistId" to "artist / 中文",
                "name" to "Artist", "coverUrl" to null, "albumCount" to 3),
            LibrarySelectedItem.ServerArtist("server-a", "artist / 中文", "Artist", null, 3).saveState()
        )
    }

    @Test
    fun `library saver rejects incomplete saved state`() {
        val invalid = listOf(
            mapOf("playlistId" to 1L),
            mapOf("type" to "unknown"),
            mapOf("type" to "local", "playlistId" to "1"),
            mapOf("type" to "localArtist", "artistName" to " "),
            mapOf("type" to "serverAlbum", "profileId" to " ", "albumId" to "album-1"),
            mapOf("type" to "serverAlbum", "profileId" to "server-a"),
            mapOf("type" to "serverAlbum", "profileId" to "server-a", "albumId" to 1L),
            mapOf("type" to "serverArtist", "profileId" to " ", "artistId" to "artist-1"),
            mapOf("type" to "serverArtist", "profileId" to "server-a"),
            mapOf("type" to "serverArtist", "profileId" to "server-a", "artistId" to 1L),
            mapOf("type" to "netease"),
            mapOf("type" to "neteaseAlbum", "album" to "not a map"),
            mapOf("type" to "neteaseArtist", "artistId" to 0L, "artistName" to "Artist"),
            mapOf("type" to "neteaseArtist", "artistId" to 42L, "artistName" to ""),
            mapOf("type" to "neteaseArtistAlbum", "artistId" to 42L, "artistName" to "Artist"),
            mapOf("type" to "neteaseArtistAlbum", "album" to album.toSaveMap()),
            mapOf("type" to "bili"),
            mapOf("type" to "ytmusic"),
            mapOf("type" to "biliArtist", "mid" to 0L, "name" to "Up"),
            mapOf("type" to "biliArtist", "mid" to 99L, "name" to " "),
            mapOf("type" to "youtubeArtist", "browseId" to "", "title" to "Creator"),
            mapOf("type" to "youtubeArtist", "browseId" to "UC1")
        )

        invalid.forEach { saved -> assertNull(saved.toString(), restore(librarySelectedItemSaver, saved)) }
    }

    @Test
    fun `library saver fills optional fields with defaults`() {
        assertEquals(
            LibrarySelectedItem.Hot(monthly = false),
            restore(librarySelectedItemSaver, mapOf("type" to "hot", "monthly" to "yes"))
        )
        assertEquals(
            LibrarySelectedItem.Local(playlistId = 5L),
            restore(librarySelectedItemSaver, mapOf("type" to "local", "playlistId" to 5))
        )
        assertEquals(
            LibrarySelectedItem.ServerAlbum("server-a", "album-1", "", "", null, 0),
            restore(librarySelectedItemSaver, mapOf("type" to "serverAlbum", "profileId" to "server-a", "albumId" to "album-1"))
        )
        assertEquals(
            LibrarySelectedItem.ServerArtist("server-a", "artist-1", "", null, 0),
            restore(librarySelectedItemSaver, mapOf("type" to "serverArtist", "profileId" to "server-a", "artistId" to "artist-1"))
        )
        assertEquals(
            LibrarySelectedItem.ServerArtist("server-b", "artist-1", "", null, 0),
            restore(librarySelectedItemSaver, mapOf("type" to "serverArtist", "profileId" to "server-b",
                "artistId" to "artist-1", "albumCount" to -3))
        )
        assertEquals(
            LibrarySelectedItem.BiliUploader(BiliUploaderSummary(mid = 99L, name = "Up", avatarUrl = "")),
            restore(librarySelectedItemSaver, mapOf("type" to "biliArtist", "mid" to 99, "name" to "Up"))
        )
        assertEquals(
            LibrarySelectedItem.YouTubeCreator(browseId = "UC1", title = "Creator", subtitle = "", coverUrl = ""),
            restore(librarySelectedItemSaver, mapOf("type" to "youtubeArtist", "browseId" to "UC1", "title" to "Creator"))
        )
    }

    @Test
    fun `home saver round trips every selected item type and rejects unknown state`() {
        val items = listOf(
            null,
            HomeSelectedItem.Local(playlistId = 3L),
            HomeSelectedItem.LocalArtist(artistName = "Local Artist"),
            HomeSelectedItem.Netease(playlist),
            HomeSelectedItem.NeteaseAlbumList(album),
            HomeSelectedItem.Bili(bili),
            HomeSelectedItem.YouTubeMusic(youtube),
            HomeSelectedItem.NeteaseSongSection(NeteaseHomeSongSource.TOP_SOARING),
            HomeSelectedItem.NeteasePlaylistSection(NeteaseHomePlaylistSource.PERSONALIZED),
            HomeSelectedItem.PodcastSection(HomePodcastSource.HOT),
            HomeSelectedItem.PodcastSection(category),
            HomeSelectedItem.Podcast(podcast),
            HomeSelectedItem.Podcast(podcast, HomePodcastSource.RECOMMENDED),
            HomeSelectedItem.Podcast(podcast, category),
            HomeSelectedItem.NeteasePlaylistSectionDetail(
                playlist = playlist,
                parentSource = NeteaseHomePlaylistSource.HOT_PLAYLISTS
            )
        )

        items.forEach { item -> assertEquals(item, roundTrip(homeSelectedItemSaver, item)) }
        assertEquals(mapOf("type" to "neteaseAlbum", "album" to album.toSaveMap()), HomeSelectedItem.NeteaseAlbumList(album).saveState())
        assertNull(restore(homeSelectedItemSaver, mapOf("type" to "hot", "monthly" to true)))
        assertNull(restore(homeSelectedItemSaver, mapOf("type" to "localArtist", "artistName" to "")))
        assertNull(restore(homeSelectedItemSaver, mapOf("type" to "local")))
        assertNull(restore(homeSelectedItemSaver, mapOf("type" to "podcastSection", "source" to "gone")))
        assertNull(restore(homeSelectedItemSaver, mapOf("type" to "podcastSection", "categoryId" to 3L)))
        assertNull(restore(homeSelectedItemSaver, mapOf("type" to "podcast")))
    }

    @Test
    fun `home saver rejects playlist section detail without a parent source`() {
        assertNull(
            restore(
                homeSelectedItemSaver,
                mapOf("type" to "neteasePlaylistSectionDetail", "playlist" to playlist.toSaveMap())
            )
        )
        assertNull(
            restore(
                homeSelectedItemSaver,
                mapOf("type" to "neteasePlaylistSectionDetail", "source" to "PERSONALIZED")
            )
        )
    }

    @Test
    fun `recent entries open the matching platform detail`() {
        val base = UsageEntry(
            id = 5L,
            name = "Recent",
            picUrl = null,
            trackCount = 6,
            source = "",
            lastOpened = 100L,
            openCount = 1
        )

        assertEquals(
            HomeSelectedItem.Netease(PlaylistSummary(id = 5L, name = "Recent", picUrl = "", playCount = 0L, trackCount = 6)),
            recentSelectedItem(base.copy(source = "netease", picUrl = null))
        )
        assertEquals(
            HomeSelectedItem.NeteaseAlbumList(AlbumSummary(id = 5L, name = "Recent", picUrl = "pic", size = 6)),
            recentSelectedItem(base.copy(source = "neteaseAlbum", picUrl = "pic"))
        )
        assertEquals(HomeSelectedItem.Local(5L), recentSelectedItem(base.copy(source = "LOCAL")))
        assertEquals(HomeSelectedItem.LocalArtist("Recent"), recentSelectedItem(base.copy(source = "localArtist")))
        assertNull(recentSelectedItem(base.copy(source = "spotify")))
    }

    @Test
    fun `recent podcast entries open the podcast detail`() {
        val entry = UsageEntry(
            id = 77L,
            name = "Podcast",
            picUrl = "podcast-cover",
            trackCount = 9,
            source = "neteasePodcast",
            lastOpened = 100L,
            openCount = 1
        )

        val expected = HomeSelectedItem.Podcast(
            NeteasePodcastRadio(77L, "Podcast", "podcast-cover", programCount = 9)
        )
        assertEquals(expected, recentSelectedItem(entry))
        assertEquals(expected, recentSelectedItem(entry.copy(source = "NETEASEPODCAST")))
        assertNull(recentSelectedItem(entry.copy(id = 0L)))
    }

    @Test
    fun `recent bili entries default missing ids and unknown kinds`() {
        val entry = UsageEntry(
            id = 5L,
            name = "Fav",
            picUrl = "cover",
            trackCount = 6,
            source = "bili",
            lastOpened = 100L,
            openCount = 1,
            subtype = "NOT_A_KIND"
        )

        assertEquals(
            HomeSelectedItem.Bili(
                BiliPlaylist(
                    mediaId = 5L,
                    fid = 0L,
                    mid = 0L,
                    title = "Fav",
                    count = 6,
                    coverUrl = "cover",
                    kind = BiliPlaylistKind.CREATED_FAVORITE,
                    subtitle = ""
                )
            ),
            recentSelectedItem(entry)
        )
        assertEquals(
            HomeSelectedItem.Bili(
                BiliPlaylist(
                    mediaId = 5L,
                    fid = 7L,
                    mid = 8L,
                    title = "Fav",
                    count = 6,
                    coverUrl = "cover",
                    kind = BiliPlaylistKind.COLLECTION,
                    subtitle = "season"
                )
            ),
            recentSelectedItem(entry.copy(fid = 7L, mid = 8L, subtype = "COLLECTION", subtitle = "season"))
        )
    }

    @Test
    fun `recent youtube music entries resolve browse and playlist ids`() {
        val entry = UsageEntry(
            id = 0L,
            name = "Mix",
            picUrl = null,
            trackCount = 4,
            source = "youtubeMusic",
            lastOpened = 100L,
            openCount = 1
        )

        fun expected(browseId: String, playlistId: String) = HomeSelectedItem.YouTubeMusic(
            YouTubeMusicPlaylist(
                browseId = browseId,
                playlistId = playlistId,
                title = "Mix",
                subtitle = "",
                coverUrl = "",
                trackCount = 4
            )
        )

        assertEquals(expected("VLPL1", "PL1"), recentSelectedItem(entry.copy(playlistId = "PL1")))
        assertEquals(expected("VLPL1", "VLPL1"), recentSelectedItem(entry.copy(playlistId = "VLPL1")))
        assertEquals(expected("VLPL2", "PL2"), recentSelectedItem(entry.copy(browseId = "VLPL2")))
        assertEquals(expected("MPRE1", "MPRE1"), recentSelectedItem(entry.copy(browseId = "MPRE1", playlistId = " ")))
        assertEquals(expected("VLPL3", "PL9"), recentSelectedItem(entry.copy(browseId = "VLPL3", playlistId = "PL9")))
        assertNull(recentSelectedItem(entry.copy(browseId = " ", playlistId = "")))
        assertNull(recentSelectedItem(entry))
    }

    private fun <T> roundTrip(saver: Saver<T?, Any>, value: T?): T? {
        val scope = SaverScope { true }
        val saved = with(saver) { scope.save(value) }
        return saved?.let(saver::restore)
    }

    private fun <T> restore(saver: Saver<T?, Any>, saved: Map<String, Any?>): T? =
        saver.restore(saved.flatMap { (key, value) -> listOf(key, value) })
}
