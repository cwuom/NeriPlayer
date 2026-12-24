package moe.ouom.neriplayer.platform.subsonic.repository

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicCredentials
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class SubsonicSessionTest {
    private val profile = SubsonicProfile("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/", "user")
    private val other = "0a8a8fc4-1e35-4b5a-884d-8bb2423cc791"
    private val requests = mutableListOf<HttpUrl>()

    private fun session(scope: CoroutineScope, status: Int = 200, body: String = "", onRequest: () -> Unit = {}): SubsonicSession {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        `when`(accounts.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "test-password"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request().url
            onRequest()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("Reply")
                .body("""{"subsonic-response":{"status":"ok"${if (body.isEmpty()) "" else ",$body"}}}"""
                    .toResponseBody("application/json".toMediaType())).build()
        }.build()
        return SubsonicRepository(accounts, SubsonicClient(client), SubsonicBrowseCache(scope = scope)).session
    }

    private fun song(id: String, profileId: String = profile.id) = ServerSongRef(profileId, id).let { ref ->
        SongItem(ref.numericId, id, "", "", 0L, 1L, null, mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
    }

    private fun sent(name: String) = requests.single().queryParameter(name)

    @Test fun `the saved queue continues at its song and position`() = runTest {
        val queue = requireNotNull(session(backgroundScope, body = """"playQueue":{"current":"b","position":12345,"changedBy":"Web",
            "entry":[{"id":"a","title":"A"},{"id":"b","title":"B"},{"id":"a","title":"A"}]}""").playQueue(profile.id))
        assertEquals(listOf("a", "b", "a"), queue.songs.map { ServerSongRef.from(it)?.songId })
        assertEquals(Triple(1, 12_345L, "Web"), Triple(queue.currentIndex, queue.positionMs, queue.changedBy))
    }

    @Test fun `a queue without a known current song starts at the beginning`() = runTest {
        val queue = requireNotNull(session(backgroundScope,
            body = """"playQueue":{"current":"gone","position":9000,"entry":[{"id":"a","title":"A"}]}""").playQueue(profile.id))
        assertEquals(0 to 0L, queue.currentIndex to queue.positionMs)
        assertNull(session(backgroundScope, body = """"playQueue":{"username":"user"}""").playQueue(profile.id))
        assertNull(session(backgroundScope).playQueue(profile.id))
    }

    @Test fun `only songs of the server are saved, in order`() = runTest {
        val queue = listOf(song("a"), song("x", other), song("b"), SongItem(1L, "Local", "", "", 0L, 1L, null), song("a"))
        assertEquals(3, session(backgroundScope).savePlayQueue(profile.id, queue, 2, 4_000L))
        assertEquals(listOf("a", "b", "a"), requests.single().queryParameterValues("id"))
        assertEquals("b" to "4000", sent("current") to sent("position"))
    }

    @Test fun `an earlier queue never reaches the server after a later one`() = runTest {
        val slow = CountDownLatch(1)
        val session = session(backgroundScope) { if (requests.size == 1) slow.await(5, TimeUnit.SECONDS) }
        val first = launch { session.savePlayQueue(profile.id, listOf(song("a")), 0, 0L) }
        val second = launch { session.savePlayQueue(profile.id, listOf(song("b")), 0, 0L) }
        testScheduler.runCurrent()
        assertTrue(requests.size <= 1)
        slow.countDown()
        joinAll(first, second)
        assertEquals(listOf("a", "b"), requests.map { it.queryParameter("current") })
    }

    @Test fun `playing something else saves the next song of the server from its start`() = runTest {
        val queue = listOf(song("a"), song("x", other), song("b"))
        assertEquals(2, session(backgroundScope).savePlayQueue(profile.id, queue, 1, 4_000L))
        assertEquals("b" to "0", sent("current") to sent("position"))
    }

    @Test fun `nothing is sent when the queue has no song of the server`() = runTest {
        assertEquals(0, session(backgroundScope).savePlayQueue(profile.id, listOf(song("x", other)), 0, 0L))
        assertTrue(requests.isEmpty())
    }

    @Test fun `a long queue keeps the current song and what follows`() {
        assertEquals(0 until 3, SubsonicSession.queueWindow(3, 2))
        assertEquals(0 until 200, SubsonicSession.queueWindow(1_000, 0))
        assertEquals(480 until 680, SubsonicSession.queueWindow(1_000, 500))
        assertEquals(800 until 1_000, SubsonicSession.queueWindow(1_000, 999))
    }

    @Test fun `a share returns the address the server made`() = runTest {
        val url = "https://music.example.test/share/AbC123"
        assertEquals(url, session(backgroundScope, body = """"shares":{"share":[{"id":"AbC123","url":"$url"}]}""").share(ServerSongRef(profile.id, "song")))
        assertEquals("song", sent("id"))
        for (body in listOf(""""shares":{}""", """"shares":{"share":[{"id":"x","url":"javascript:alert(1)"}]}""")) {
            val error = runCatching { session(backgroundScope, body = body).share(ServerSongRef(profile.id, "song")) }.exceptionOrNull()
            assertTrue(error is SubsonicException)
            assertFalse(isServerShareDisabled(requireNotNull(error)))
        }
    }

    @Test fun `only Navidrome is given the ID of a playlist, other servers get its songs`() = runTest {
        val playlist = ServerAlbum(profile.id, "12", "List", "me", null, 2, ServerCollectionKind.PLAYLIST)
        val reply = """"shares":{"share":[{"id":"x","url":"https://example.test/share/x"}]},
            "playlist":{"id":"12","name":"List","entry":[{"id":"a","title":"A"},{"id":"b","title":"B"}]}"""
        for ((type, ids) in listOf(""""type":"navidrome",""" to listOf("12"), "" to listOf("a", "b"))) {
            requests.clear()
            assertEquals("https://example.test/share/x", session(backgroundScope, body = type + reply).share(playlist))
            assertEquals(ids, requests.last().queryParameterValues("id"))
        }
    }

    @Test fun `a playlist that does not fit into one share is refused instead of cut`() = runTest {
        val playlist = ServerAlbum(profile.id, "12", "List", "me", null, 2, ServerCollectionKind.PLAYLIST)
        fun reply(count: Int) = """"shares":{"share":[{"id":"x","url":"https://example.test/share/x"}]},"playlist":{"id":"12","name":"List",
            "entry":[${(1..count).joinToString { """{"id":"s$it","title":"T"}""" }}]}"""
        val error = runCatching { session(backgroundScope, body = reply(201)).share(playlist) }.exceptionOrNull()
        assertEquals(SubsonicFailureKind.TOO_MANY_SONGS, (error as SubsonicException).kind)
        assertFalse(requests.any { it.encodedPath.contains("createShare") })
        assertEquals("https://example.test/share/x", session(backgroundScope, body = reply(200)).share(playlist))

        // 重复的歌也是歌单的一部分，不能悄悄少掉
        requests.clear()
        session(backgroundScope, body = reply(2).replace("\"id\":\"s2\"", "\"id\":\"s1\"")).share(playlist)
        assertEquals(listOf("s1", "s1"), requests.single { it.encodedPath.contains("createShare") }.queryParameterValues("id"))
    }

    @Test fun `a server without sharing is told apart from other failures`() = runTest {
        suspend fun failure(status: Int) = requireNotNull(
            runCatching { session(backgroundScope, status = status).share(ServerSongRef(profile.id, "song")) }.exceptionOrNull())
        assertTrue(isServerShareDisabled(failure(501)))
        assertTrue(isServerShareDisabled(failure(404)))
        assertFalse(isServerShareDisabled(failure(500)))
        assertFalse(isServerShareDisabled(IllegalStateException()))
    }
}
