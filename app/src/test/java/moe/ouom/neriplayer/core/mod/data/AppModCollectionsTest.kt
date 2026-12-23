package moe.ouom.neriplayer.core.mod.data

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.mod.AppModPlatform
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_NETEASE_ARTIST
import moe.ouom.neriplayer.data.playlist.favorite.FAVORITE_SOURCE_YOUTUBE_ARTIST
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.data.ModCollection
import moe.ouom.neriplayer.mod.broker.data.ModCollectionKind
import moe.ouom.neriplayer.platform.library.AccountCollection
import moe.ouom.neriplayer.platform.library.AccountLibrary
import moe.ouom.neriplayer.platform.library.AccountLyrics
import moe.ouom.neriplayer.platform.library.AccountShelf
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock

/** 应用里收藏的，和平台账号里看得到的 */
class AppModCollectionsTest {
    private val song = SongItem(1, "晴天", "周杰伦", "Netease叶惠美", 0, 269_000, null, channelId = "netease", audioId = "1")

    private fun failure(block: suspend () -> Unit): String =
        runCatching { runBlocking { block() } }.exceptionOrNull().also { assertTrue("$it", it is IOException) }?.message.orEmpty()

    private val favorites = MutableStateFlow(emptyList<FavoritePlaylist>())
    private val repository = mock(FavoritePlaylistRepository::class.java).also { `when`(it.favorites).thenReturn(favorites) }
    private val saved = FavoriteModCollections({ repository }) { platform, id -> "bili-playlist/v1/COLLECTION/30/8".takeIf { platform == "bilibili" && id == "season:3" } }

    private fun favorite(id: Long, source: String, browseId: String? = null, playlistId: String? = null) =
        FavoritePlaylist(id, "$source $id", null, 1, source, browseId, playlistId, songs = listOf(song), addedTime = 5)

    @Test
    fun savedThingsHaveTheSameNumbersAsOnThePlatform() = runBlocking {
        `when`(repository.awaitInitialized()).thenReturn(true)
        favorites.value = listOf(
            favorite(1, "netease"), favorite(2, "neteaseAlbum"), favorite(3, FAVORITE_SOURCE_NETEASE_ARTIST),
            favorite(4, "bili"), favorite(5, "bili", "bili-playlist/v1/COLLECTION/30/8"), favorite(6, "bili", "bili-playlist/v1/SERIES/30/8"),
            favorite(-7, "youtubeMusic", "VLPL1", "PL1"), favorite(-8, "youtubeMusic", "VLPL2"),
            favorite(-9, FAVORITE_SOURCE_YOUTUBE_ARTIST, "UC1"), favorite(10, "something new")
        )
        assertEquals(
            listOf(
                "netease playlist 1", "netease album 2", "netease artist 3", "bilibili playlist 4", "bilibili playlist season:5",
                "bilibili playlist series:6", "youtube playlist PL1", "youtube playlist PL2", "youtube artist UC1"
            ),
            saved.all().map { "${it.platform} ${it.kind.id} ${it.id}" }
        )
        assertEquals(listOf(song), saved.songs(ModCollection("youtube", ModCollectionKind.Playlist, "PL2")))
        assertTrue("is not saved" in failure { saved.songs(ModCollection("netease", ModCollectionKind.Album, "1")) })
        `when`(repository.awaitInitialized()).thenReturn(false)
        assertTrue("could not be read" in failure { saved.all() })
    }

    /** 把写进去的那条照原样放进名单，和真的仓库一样 */
    private suspend fun savesInto(item: ModCollection, id: Long, source: String, browseId: String?, playlistId: String?) {
        doAnswer {
            favorites.value += favorite(id, source, browseId, playlistId)
        }.`when`(repository).addFavorite(id, item.title, null, 1, source, browseId, playlistId, item.creator, listOf(song))
        saved.save(item, listOf(song))
        assertTrue(item.id, saved.all().any { it.platform == item.platform && it.id == item.id })
    }

    @Test
    fun savingKeepsWhatTheAppNeedsToOpenItAgain() = runBlocking {
        `when`(repository.awaitInitialized()).thenReturn(true)
        savesInto(ModCollection("netease", ModCollectionKind.Artist, "3", "歌手"), 3, FAVORITE_SOURCE_NETEASE_ARTIST, null, null)
        savesInto(ModCollection("bilibili", ModCollectionKind.Playlist, "season:3", "合集", "up"), 3, "bili", "bili-playlist/v1/COLLECTION/30/8", null)
        savesInto(ModCollection("youtube", ModCollectionKind.Playlist, "PL1", "list"), stableYouTubeMusicId("PL1"), "youtubeMusic", "VLPL1", "PL1")
        savesInto(ModCollection("youtube", ModCollectionKind.Artist, "UC1", "singer"), stableYouTubeMusicId("UC1"), FAVORITE_SOURCE_YOUTUBE_ARTIST, "UC1", null)
        assertTrue("cannot save albums" in failure { saved.save(ModCollection("bilibili", ModCollectionKind.Album, "1"), emptyList()) })
        assertTrue("is not the id of any playlist" in failure { saved.save(ModCollection("netease", ModCollectionKind.Playlist, "x"), emptyList()) })
        assertTrue("could not be saved" in failure { saved.save(ModCollection("netease", ModCollectionKind.Playlist, "9"), emptyList()) })
    }

    @Test
    fun anAlbumOfYouTubeIsKeptTheWayTheAppKeepsIt() = runBlocking {
        `when`(repository.awaitInitialized()).thenReturn(true)
        val album = ModCollection("youtube", ModCollectionKind.Album, "OLAK5uy_1", "album", "singer")
        savesInto(album, stableYouTubeMusicId("OLAK5uy_1"), "youtubeMusic", "VLOLAK5uy_1", "OLAK5uy_1")
        savesInto(album.copy(id = "MPREb_1"), stableYouTubeMusicId("MPREb_1"), "youtubeMusic", "MPREb_1", "MPREb_1")
        for (kind in listOf(ModCollectionKind.Album, ModCollectionKind.Playlist)) assertEquals("$kind", listOf(song), saved.songs(album.copy(kind = kind)))
    }

    @Test
    fun removingIsCheckedAfterwards() = runBlocking {
        `when`(repository.awaitInitialized()).thenReturn(true)
        val item = ModCollection("netease", ModCollectionKind.Playlist, "1")
        saved.remove(item)
        favorites.value = listOf(favorite(1, "netease"), favorite(1, "neteaseAlbum"))
        assertTrue("could not be removed" in failure { saved.remove(item) })
        doAnswer { favorites.value = favorites.value.drop(1) }.`when`(repository).removeFavorite(1, "netease")
        saved.remove(item)
        assertEquals(listOf(ModCollectionKind.Album), saved.all().map { it.kind })
    }

    private val library = mock(AccountLibrary::class.java).also { `when`(it.signedIn).thenReturn(true) }
    private val shelf = AccountShelf(
        collections = mapOf(
            AccountShelf.PLAYLISTS to { listOf(AccountCollection("5", "歌单", "someone", 3)) },
            AccountShelf.ALBUMS to { listOf(AccountCollection("6", "专辑")) }
        ),
        tracks = mapOf(AccountShelf.DAILY to { listOf(song) }),
        contents = mapOf(AccountShelf.ALBUMS to { id -> listOf(song.copy(name = "album $id")) }),
        song = { id -> song.takeIf { id == "1" } },
        lyrics = { AccountLyrics("a", "b") }
    )
    private val shelves = AppModShelves(
        listOf(
            AppModPlatform("netease", shelf = { shelf }) { library },
            AppModPlatform("youtube", shelf = { AccountShelf(emptyMap(), emptyMap(), emptyMap(), { null }, null) }) { library }
        )
    )

    @Test
    fun aPlatformSaysWhatItDoesNotHave() = runBlocking {
        assertEquals(listOf("playlists", "albums", "daily", "lyrics"), shelves.offers("netease"))
        val (playlist) = shelves.collections("netease", "playlists")
        assertEquals(ModCollection("netease", ModCollectionKind.Playlist, "5", "歌单", "someone", 3), playlist)
        assertEquals(ModCollectionKind.Album, shelves.collections("netease", "albums").single().kind)
        assertEquals("netease has no artists to list, use one of playlists, albums", failure { shelves.collections("netease", "artists") })
        assertEquals("youtube has no daily to list", failure { shelves.tracks("youtube", "daily") })
        assertEquals(listOf(song), shelves.tracks("netease", "daily"))
        assertTrue("there is no platform" in failure { shelves.offers("other") })
    }

    @Test
    fun whatNeedsASignInSaysSo() = runBlocking {
        `when`(library.signedIn).thenReturn(false)
        val calls = listOf<suspend () -> Any?>(
            { shelves.collections("netease", "playlists") }, { shelves.tracks("netease", "daily") }, { shelves.song("netease", "1") },
            { shelves.lyrics("netease", "1") }, { shelves.songs(ModCollection("netease", ModCollectionKind.Playlist, "5")) }
        )
        for (call in calls) assertEquals("netease", assertThrows(ModSignedOutException::class.java) { runBlocking { call() } }.platform)
        assertEquals("the list of what there is does not", 4, shelves.offers("netease").size)
    }

    @Test
    fun theSongsOfAnItemComeFromTheRightPlace() = runBlocking {
        `when`(library.songs("5")).thenReturn(listOf(song))
        assertEquals(listOf(song), shelves.songs(ModCollection("netease", ModCollectionKind.Playlist, "5")))
        assertEquals("album 6", shelves.songs(ModCollection("netease", ModCollectionKind.Album, "6")).single().name)
        assertTrue("cannot be listed" in failure { shelves.songs(ModCollection("netease", ModCollectionKind.Artist, "7")) })
        assertEquals(song to null, shelves.song("netease", "1") to shelves.song("netease", "2"))
        assertEquals("a" to "b", shelves.lyrics("netease", "1")?.let { it.lyric to it.translated })
        assertEquals("youtube has no lyrics", failure { shelves.lyrics("youtube", "1") })
        assertNull(shelves.origin("netease", "5"))
    }
}
