package moe.ouom.neriplayer.platform.library

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.bilibili.collection.BiliWatchLaterItem
import moe.ouom.neriplayer.data.model.bilibili.collection.CollectionArchiveItem
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicLibraryPlaylist
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicLyrics
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicVideoMetadata
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** 各个平台的账号里除了自己的歌单还看得到什么 */
class AccountShelfTest {
    private val netease = mock(NeteaseClient::class.java).also { `when`(it.hasLogin()).thenReturn(true) }
    private val neteaseShelf = neteaseAccountShelf(netease)
    private val bilibili = mock(BiliClient::class.java).also { `when`(it.loginAccountMid()).thenReturn(42L) }
    private val biliShelf = biliAccountShelf(bilibili)
    private val youtube = mock(YouTubeMusicClient::class.java).also { `when`(it.signedIn).thenReturn(true) }
    private val youTubeShelf = youTubeAccountShelf(youtube)

    private suspend fun AccountShelf.list(what: String) = collections.getValue(what)()

    private fun failure(read: suspend () -> Unit): String =
        runCatching { runBlocking { read() } }.exceptionOrNull().also { assertTrue("$it", it is IOException) }?.message.orEmpty()

    @Test
    fun `every platform says what it can list`() {
        assertEquals(listOf("playlists", "albums", "artists", "recommended", "daily", "cloud", "lyrics"), neteaseShelf.offers)
        assertEquals(listOf("playlists", "later"), biliShelf.offers)
        assertEquals(listOf("artists", "recommended", "lyrics"), youTubeShelf.offers)
    }

    @Test
    fun `playlists of others are read to the last page`(): Unit = runBlocking {
        `when`(netease.getCurrentUserId()).thenReturn(7L)
        `when`(netease.getUserPlaylists(7L, 0, 1000)).thenReturn(
            """{"code":200,"more":true,"playlist":[{"id":1,"name":"mine","creator":{"userId":7}},
              {"id":2,"name":"theirs","trackCount":4,"coverImgUrl":"http://p1.music.126.net/a.jpg","creator":{"userId":8,"nickname":"someone"}}]}"""
        )
        `when`(netease.getUserPlaylists(7L, 2, 1000)).thenReturn(
            """{"code":200,"more":false,"playlist":[{"id":2,"name":"theirs"},{"id":3,"name":"more","creator":{"userId":9}}]}"""
        )
        val lists = neteaseShelf.list("playlists")
        assertEquals(AccountCollection("2", "theirs", "someone", 4, "https://p1.music.126.net/a.jpg"), lists.first())
        assertEquals(listOf("2", "3"), lists.map { it.id })
    }

    @Test
    fun `a list that stops halfway is an error`() {
        `when`(netease.getUserStaredAlbums(0L, 0, 100)).thenReturn(album(1))
        `when`(netease.getUserStaredAlbums(0L, 1, 100)).thenReturn("""{"code":500,"message":"busy"}""")
        assertEquals("NetEase refused the request (500)", failure { neteaseShelf.list("albums") })
        `when`(netease.getUserStaredAlbums(0L, 1, 100)).thenReturn(album(1))
        assertTrue("same page" in failure { neteaseShelf.list("albums") })
        `when`(netease.getUserStaredAlbums(0L, 1, 100)).thenReturn("""{"code":200,"playlist":[]}""")
        assertEquals(
            listOf(AccountCollection("1", "album 1", songCount = 9, coverUrl = "https://c/1.jpg")), runBlocking { neteaseShelf.list("albums") }
        )
    }

    @Test
    fun `a page that is empty although more was promised is an error`() {
        `when`(netease.getCurrentUserId()).thenReturn(7L)
        `when`(netease.getUserPlaylists(7L, 0, 1000)).thenReturn("""{"code":200,"more":true,"playlist":[{"id":2,"name":"theirs"}]}""")
        `when`(netease.getUserPlaylists(7L, 1, 1000)).thenReturn("""{"code":200,"more":true,"playlist":[]}""")
        assertEquals("NetEase said there was more but sent nothing, try again later", failure { neteaseShelf.list("playlists") })
        `when`(netease.getUserPlaylists(7L, 1, 1000)).thenReturn("""{"code":200,"more":false,"playlist":[]}""")
        assertEquals(listOf("2"), runBlocking { neteaseShelf.list("playlists") }.map { it.id })
    }

    private fun album(id: Int) =
        """{"code":200,"playlist":[{"dataInfo":{"picUrl":"http://c/$id.jpg","data":{"id":$id,"name":"album $id","size":9}}}]}"""

    @Test
    fun `the other lists of the account`(): Unit = runBlocking {
        `when`(netease.getFollowedArtists(0, 50)).thenReturn("""{"code":200,"hasMore":false,"data":[{"id":5,"name":"singer","musicSize":3}]}""")
        assertEquals(listOf(Triple("5", "singer", 3)), neteaseShelf.list("artists").map { Triple(it.id, it.title, it.songCount) })
        `when`(netease.getDailyRecommendedPlaylists()).thenReturn("""{"code":200,"recommend":[{"id":6,"name":"for you","picUrl":"https://c/6.jpg"},{"id":0}]}""")
        assertEquals(listOf("6" to "https://c/6.jpg"), neteaseShelf.list("recommended").map { it.id to it.coverUrl })
        `when`(netease.getDailyRecommendedSongs()).thenReturn("""{"code":200,"data":{"dailySongs":[{"id":8,"name":"today","dt":1000}]}}""")
        assertEquals(listOf("today"), neteaseShelf.tracks.getValue("daily")().map { it.name })
        `when`(netease.getCloudSongsCancellable(0, 200)).thenReturn("""{"code":200,"count":0,"data":[]}""")
        assertTrue(neteaseShelf.tracks.getValue("cloud")().isEmpty())
        `when`(netease.getAlbumDetail(4L)).thenReturn("""{"code":200,"album":{"name":"a"},"songs":[{"id":9,"name":"inside","dt":1000}]}""")
        assertEquals(listOf("inside"), neteaseShelf.contents.getValue("albums")("4").map { it.name })
    }

    @Test
    fun `a song and its lyrics are found by number`(): Unit = runBlocking {
        `when`(netease.getSongDetailByIdsCancellable(listOf(9L))).thenReturn("""{"code":200,"songs":[{"id":9,"name":"one","dt":1000}]}""")
        assertEquals("one", neteaseShelf.song("9")?.name)
        `when`(netease.getSongDetailByIdsCancellable(listOf(10L))).thenReturn("""{"code":200,"songs":[]}""")
        assertNull(neteaseShelf.song("10"))
        `when`(netease.getLyricNew(9L)).thenReturn("""{"code":200,"lrc":{"lyric":"[00:01.00]a"},"tlyric":{"lyric":""},"romalrc":{"lyric":"[00:01.00]b"}}""")
        assertEquals(AccountLyrics("[00:01.00]a", null, "[00:01.00]b"), neteaseShelf.lyrics?.invoke("9"))
        for (id in listOf("+9", "09", "-1", "x")) assertTrue("is not a song" in failure { neteaseShelf.song(id) })
    }

    /** 客户端的错误说明里有对方的整段回答，脚本只该知道是哪个平台、什么代码 */
    @Test
    fun `what a platform answered never gets into the message`() {
        val vague = "could not be reached or sent an unexpected answer"
        `when`(netease.getCurrentUserId()).thenThrow(IllegalStateException("""{"account":{"userName":"13800000000"}}"""))
        assertEquals("NetEase $vague", failure { neteaseShelf.list("playlists") })
        `when`(netease.getUserStaredAlbums(0L, 0, 100)).thenAnswer { throw IOException("""HTTP 403: {"userName":"13800000000"}""") }
        assertEquals("NetEase refused the request (403)", failure { neteaseShelf.list("albums") })
        runBlocking {
            doAnswer { throw IOException("Bili folders failed: code=-101, message=secret") }.`when`(bilibili).getUserCollectedFavFolders(42L, true)
            doAnswer { throw IOException("YouTube Music request failed: 401 secret") }.`when`(youtube).getFollowedArtists()
            doAnswer { throw IOException("secret 1234") }.`when`(youtube).getLyrics("v1")
        }
        assertEquals("Bilibili refused the request (-101)", failure { biliShelf.list("playlists") })
        assertEquals("YouTube Music refused the request (401)", failure { youTubeShelf.list("artists") })
        assertEquals("YouTube Music $vague", failure { youTubeShelf.lyrics?.invoke("v1") })
        `when`(netease.hasLogin()).thenReturn(false)
        assertTrue("not signed in" in failure { neteaseShelf.list("playlists") })
    }

    private val folder = FavFolder(5L, 0L, 9L, "folder", "", "", 3, null, null, null, upperName = "someone")
    private val season = FavFolder(3L, 30L, 8L, "season", "https://c/3.jpg", "", 2, null, null, null, upperName = "maker", itemType = 21)

    @Test
    fun `video collections are told apart from folders without naming the uploader`(): Unit = runBlocking {
        `when`(bilibili.getUserCollectedFavFolders(42L, true)).thenReturn(listOf(folder, season, folder.copy(mediaId = 6L, state = 1)))
        assertEquals(
            listOf(AccountCollection("5", "folder", "someone", 3), AccountCollection("season:3", "season", "maker", 2, "https://c/3.jpg")),
            biliShelf.list("playlists")
        )
        `when`(bilibili.getAllCollectionArchivesResult(8L, 3L))
            .thenReturn(BiliPagedItems(listOf(CollectionArchiveItem(11L, "BV11", "video", "", 61, null, null))))
        val video = biliShelf.contents.getValue("playlists")("season:3").single()
        assertEquals(listOf("video", "maker", "bilibili", "11", 61_000L, null), listOf(video.name, video.artist, video.channelId, video.audioId, video.durationMs, video.coverUrl))
        assertEquals("the app opens it again with this", "bili-playlist/v1/COLLECTION/30/8", biliShelf.origin("season:3"))
        assertNull(biliShelf.origin("5"))
        assertTrue("is not among the saved collections" in failure { biliShelf.origin("season:4") })
    }

    @Test
    fun `watch later is complete or an error`(): Unit = runBlocking {
        val item = BiliWatchLaterItem(1L, "BV1", "later", "https://c/1.jpg", 60, 7L, "up")
        `when`(bilibili.getAllWatchLaterItemsResult()).thenReturn(BiliPagedItems(listOf(item)))
        assertEquals(listOf("later" to "up"), biliShelf.tracks.getValue("later")().map { it.name to it.artist })
        `when`(bilibili.getAllWatchLaterItemsResult()).thenReturn(BiliPagedItems(listOf(item), missingPages = 1))
        assertTrue("every page" in failure { biliShelf.tracks.getValue("later")() })
        `when`(bilibili.loginAccountMid()).thenReturn(null)
        assertTrue("not signed in" in failure { biliShelf.tracks.getValue("later")() })
    }

    @Test
    fun `youtube lists artists recommendations and lyrics`(): Unit = runBlocking {
        `when`(youtube.getFollowedArtists()).thenReturn(listOf(YouTubeMusicCreatorSummary("UC1", "singer", "", "")))
        assertEquals(listOf(AccountCollection("UC1", "singer")), youTubeShelf.list("artists"))
        `when`(youtube.getHomePlaylistRecommendations(Int.MAX_VALUE)).thenReturn(
            listOf(YouTubeMusicLibraryPlaylist("VLPL1", "", "for you", "YouTube Music", "https://c/1.jpg", 12))
        )
        assertEquals(listOf(AccountCollection("PL1", "for you", "YouTube Music", 12, "https://c/1.jpg")), youTubeShelf.list("recommended"))
        `when`(youtube.getVideoMetadata("v1")).thenReturn(YouTubeMusicVideoMetadata("title", "author", "https://c/v1.jpg"))
        assertEquals(listOf("title", "author", "v1"), youTubeShelf.song("v1")?.let { listOf(it.name, it.artist, it.audioId) })
        assertNull(youTubeShelf.song("v2"))
        `when`(youtube.getLyrics("v1")).thenReturn(YouTubeMusicLyrics("words"))
        assertEquals("words", youTubeShelf.lyrics?.invoke("v1")?.lyric)
        assertFalse("albums" in youTubeShelf.offers)
        `when`(youtube.signedIn).thenReturn(false)
        assertTrue("not signed in" in failure { youTubeShelf.list("artists") })
    }
}
