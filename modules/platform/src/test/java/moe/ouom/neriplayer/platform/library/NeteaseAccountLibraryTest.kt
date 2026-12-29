package moe.ouom.neriplayer.platform.library

import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class NeteaseAccountLibraryTest {
    private val client = mock(NeteaseClient::class.java)
    private val session = mock(NeteaseClient.FavoriteSession::class.java)
    private val library = NeteaseAccountLibrary(client, pauseMs = 0L)

    @Before
    fun signIn() {
        `when`(client.hasLogin()).thenReturn(true)
        `when`(client.openFavoriteSession(once = true)).thenReturn(session)
    }

    private fun song(id: Long, channel: String = "netease") =
        SongItem(id, "song $id", "artist", "album", 0L, 200_000, null, channelId = channel, audioId = "$id")

    private suspend fun playlistHolds(vararg ids: Long) {
        val tracks = ids.joinToString(",") { """{"id":$it}""" }
        val detail = """{"code":200,"playlist":{"trackCount":${ids.size},"trackIds":[$tracks]}}"""
        `when`(client.getPlaylistDetailCancellable(91L)).thenReturn(detail)
        `when`(client.getPlaylistDetail(91L)).thenReturn(detail)
    }

    private fun likedPlaylistIs(id: Long) {
        `when`(client.getLikedPlaylistId(0)).thenReturn("""{"code":200,"playlistId":$id}""")
    }

    @Test
    fun `only own playlists are listed and the liked one is marked`(): Unit = runBlocking {
        `when`(client.getCurrentUserId()).thenReturn(7L)
        `when`(client.getUserPlaylists(7L, 0, 1000)).thenReturn(
            """{"code":200,"playlist":[
              {"id":1,"name":"liked","trackCount":3,"specialType":5,"creator":{"userId":7}},
              {"id":2,"name":"mine","trackCount":4,"coverImgUrl":"http://p1.music.126.net/a.jpg","creator":{"userId":7}},
              {"id":3,"name":"someone else","creator":{"userId":8}}]}"""
        )

        assertEquals(
            listOf(
                AccountPlaylist("1", "liked", 3, liked = true),
                AccountPlaylist("2", "mine", 4, coverUrl = "https://p1.music.126.net/a.jpg")
            ),
            library.playlists()
        )
    }

    @Test
    fun `songs keep the order of the playlist`(): Unit = runBlocking {
        playlistHolds(3L, 1L, 2L)
        `when`(client.getSongDetailCancellable(listOf(3L, 1L, 2L))).thenReturn(
            """{"code":200,"songs":[{"id":1,"name":"one","dt":1000},{"id":3,"name":"three","dt":3000}]}"""
        )

        assertEquals(listOf("three" to 3000L, "one" to 1000L), library.songs("91").map { it.name to it.durationMs })
    }

    @Test
    fun `songs that could not be looked up do not make a playlist shorter`(): Unit = runBlocking {
        playlistHolds(3L, 1L)
        `when`(client.getSongDetailCancellable(listOf(3L, 1L))).thenReturn("""{"code":405,"message":"slow down"}""")
        assertTold("NetEase API returned code=405") { library.songs("91") }
        `when`(client.getPlaylistDetailCancellable(91L)).thenReturn("""{"code":200,"playlist":{"trackCount":2,"trackIds":[]}}""")
        assertRefused("could not be read") { library.songs("91") }
    }

    @Test
    fun `songs are named by the account`(): Unit = runBlocking {
        playlistHolds(1L, 2L)
        `when`(client.getSongDetailCancellable(listOf(2L))).thenReturn("""{"code":200,"songs":[{"id":2,"name":"真名","dt":1000}]}""")
        assertEquals(listOf("真名"), library.find("91", listOf(song(2L), song(2L), song(9L))).map { it.name })
        for (id in listOf("+91", "091", " 91")) assertRefused("is not a playlist") { library.find(id, listOf(song(2L))) }
    }

    @Test
    fun `a new playlist is named by its number`(): Unit = runBlocking {
        `when`(session.createPlaylist("trip")).thenReturn(77L)
        assertEquals("77", library.create("trip"))
    }

    @Test
    fun `only songs that are in the playlist are removed`(): Unit = runBlocking {
        playlistHolds(1L, 2L)
        likedPlaylistIs(5L)

        assertEquals(1, library.remove("91", listOf(song(2L), song(2L), song(9L))))
        verify(session).removeFromPlaylist(91L, listOf(2L))
        assertEquals(0, library.remove("91", listOf(song(9L))))
    }

    @Test
    fun `songs leave the liked playlist by no longer being liked`(): Unit = runBlocking {
        playlistHolds(1L, 2L)
        likedPlaylistIs(91L)

        assertEquals(2, library.remove("91", listOf(song(1L), song(2L))))
        verify(session).setLiked(1L, false)
        verify(session).setLiked(2L, false)
        verify(session, never()).removeFromPlaylist(91L, listOf(1L, 2L))
    }

    @Test
    fun `an edit does not go on in another account`(): Unit = runBlocking {
        val other = mock(NeteaseClient.FavoriteSession::class.java)
        var current = session
        `when`(client.openFavoriteSession(once = true)).thenAnswer { current }
        `when`(client.getSongDetail(listOf(4L))).thenReturn("""{"code":200,"songs":[{"id":4,"name":"song 4","ar":[{"name":"artist"}],"dt":200000}]}""")
        `when`(client.createSongLiker(once = true)).thenReturn { """{"code":200}""" }
        likedPlaylistIs(91L)
        // 读歌单的时候用户换了账号
        fun detail(ids: String) = """{"code":200,"playlist":{"trackIds":[$ids]}}""".also { current = other }
        `when`(client.getPlaylistDetailCancellable(91L)).thenAnswer { detail("""{"id":1}""") }
        `when`(client.getPlaylistDetail(91L)).thenAnswer { detail("") }
        val changed = IllegalStateException("NetEase account changed")
        doAnswer { if (current !== session) throw changed else null }.`when`(session).setLiked(1L, false)
        `when`(session.addToPlaylist(91L, listOf(4L))).thenAnswer { if (current !== session) throw changed else """{"code":200}""" }

        assertRefused("account changed") { library.remove("91", listOf(song(1L))) }
        current = session
        assertRefused("did not confirm") { library.add("91", listOf(song(4L))) }
        verifyNoInteractions(other)
    }

    @Test
    fun `an unknown liked list is not taken for an ordinary playlist`(): Unit = runBlocking {
        playlistHolds(1L)
        `when`(client.getLikedPlaylistId(0)).thenReturn("""{"code":500}""")
        assertRefused("liked songs could not be found") { library.remove("91", listOf(song(1L))) }
        verify(session, never()).removeFromPlaylist(91L, listOf(1L))
    }

    @Test
    fun `songs that were unliked before a refusal are counted`(): Unit = runBlocking {
        playlistHolds(1L, 2L, 3L)
        likedPlaylistIs(91L)
        doAnswer { throw NeteaseApiException(405, "slow down") }.`when`(session).setLiked(2L, false)
        assertEquals(1, library.remove("91", listOf(song(1L), song(2L), song(3L))))
        verify(session, never()).setLiked(3L, false)
        doAnswer { throw IllegalStateException("NetEase account changed") }.`when`(session).setLiked(2L, false)
        assertEquals("switching the account ends it too", 1, library.remove("91", listOf(song(1L), song(2L), song(3L))))
        doAnswer { throw NeteaseApiException(405, "slow down") }.`when`(session).setLiked(1L, false)
        assertTold("NetEase API returned code=405") { library.remove("91", listOf(song(1L), song(2L))) }
    }

    @Test
    fun `a song that got no answer is not sent again`(): Unit = runBlocking {
        playlistHolds()
        `when`(client.getSongDetail(listOf(4L))).thenReturn("""{"code":200,"songs":[{"id":4,"name":"song 4","ar":[{"name":"artist"}],"dt":200000}]}""")
        `when`(client.createSongLiker(once = true)).thenReturn { """{"code":200}""" }
        `when`(session.addToPlaylist(91L, listOf(4L))).thenThrow(IllegalStateException("connection reset"))
        assertRefused("did not confirm") { library.add("91", listOf(song(4L))) }
        verify(session, times(1)).addToPlaylist(91L, listOf(4L))
    }

    @Test
    fun `adding reports how many are new and why nothing could be added`(): Unit = runBlocking {
        playlistHolds(1L)
        `when`(client.getSongDetail(listOf(1L))).thenReturn("""{"code":200,"songs":[{"id":1,"name":"song 1","ar":[{"name":"artist"}],"dt":200000}]}""")

        assertEquals("already there", 0, library.add("91", listOf(song(1L))))
        assertRefused("none of these songs can be added") { library.add("91", listOf(song(5L, channel = "local"))) }
    }

    @Test
    fun `likes go to the account`(): Unit = runBlocking {
        library.setLiked(song(4L), true)
        verify(session).setLiked(4L, true)
        library.setLiked(song(4L), false)
        verify(session).setLiked(4L, false)
        assertRefused("is not a song from NetEase") { library.setLiked(song(4L, channel = "bilibili"), true) }
    }

    @Test
    fun `a like that needs verification is added to the liked playlist once`(): Unit = runBlocking {
        val added = mutableListOf<Long>()
        likedPlaylistIs(91L)
        `when`(session.isCurrent).thenReturn(true)
        doAnswer { throw NeteaseApiException(524, "verification needed") }.`when`(session).setLiked(4L, true)
        `when`(client.createVerifiedPlaylistAdder(91L, once = true)).thenReturn { ids ->
            added += ids
            """{"code":200}"""
        }

        library.setLiked(song(4L), true)

        assertEquals(listOf(4L), added)
    }

    @Test
    fun `the best search result is the match`(): Unit = runBlocking {
        `when`(client.searchSongsCancellable("晴天 周杰伦")).thenReturn(
            """{"code":200,"result":{"songs":[{"id":1,"name":"晴天","ar":[{"id":6452,"name":"周杰伦"}],"dt":200000}]}}"""
        )
        val match = library.match(ImportTrackCandidate("晴天", "周杰伦", durationMs = 200_000))
        assertEquals(1L, match?.song?.id)
        assertTrue(checkNotNull(match).sure)
    }

    @Test
    fun `nothing works without an account and a changed account is a failed request`(): Unit = runBlocking {
        `when`(session.createPlaylist("trip")).thenThrow(IllegalStateException("NetEase account changed"))
        assertRefused("account changed") { library.create("trip") }
        assertRefused("is not a playlist") { library.songs("nonsense") }
        `when`(client.hasLogin()).thenReturn(false)
        assertRefused("not signed in") { library.playlists() }
    }

    private fun assertTold(message: String, action: suspend () -> Unit) {
        assertEquals(message, assertThrows(IOException::class.java) { runBlocking { action() } }.message)
    }

    private fun assertRefused(reason: String, action: suspend () -> Unit) {
        val error = assertThrows(IOException::class.java) { runBlocking { action() } }
        assertTrue("${error.message}", reason in error.message.orEmpty())
    }

    @Test
    fun `what the platform answered stays inside the app`(): Unit = runBlocking {
        fun told(failure: Exception): IOException {
            doAnswer { throw failure }.`when`(client).getCurrentUserId()
            return assertThrows(IOException::class.java) { runBlocking { library.playlists() } }
        }
        assertEquals("NetEase could not be asked: no account", told(IllegalStateException("no account: {\"code\":301,\"token\":\"secret\"}")).message)
        assertEquals("HTTP 403", told(IOException("HTTP 403: secret")).message)
        assertEquals("request failed: 401", told(IOException("request failed: 401 <html>secret")).message)
        assertEquals("NetEase sent an unexpected answer", told(IOException("{\"token\":\"secret\"}")).message)
        assertTrue("the kind of failure stays", told(UnknownHostException("no address")) is UnknownHostException)
    }

    @Test
    fun `a refusal in plain words reaches the mod as its code only`(): Unit = runBlocking {
        `when`(client.getCurrentUserId()).thenReturn(7L)
        `when`(client.getUserPlaylists(7L, 0, 1000)).thenReturn("""{"code":301,"msg":"13800000000 has to sign in again"}""")
        assertTold("NetEase refused the request with code 301") { library.playlists() }

        playlistHolds()
        `when`(client.getSongDetail(listOf(4L))).thenReturn("""{"code":200,"songs":[{"id":4,"name":"song 4","ar":[{"name":"artist"}],"dt":200000}]}""")
        `when`(client.createSongLiker(once = true)).thenReturn { """{"code":200}""" }
        `when`(session.addToPlaylist(91L, listOf(4L))).thenReturn("""{"code":400,"message":"13800000000 may not do this"}""")
        assertTold("NetEase refused the songs with code 400") { library.add("91", listOf(song(4L))) }

        doAnswer { throw NeteaseApiException(-462, "13800000000 is blocked") }.`when`(session).setLiked(4L, false)
        assertTold("NetEase API returned code=-462") { library.setLiked(song(4L), false) }
    }
}
