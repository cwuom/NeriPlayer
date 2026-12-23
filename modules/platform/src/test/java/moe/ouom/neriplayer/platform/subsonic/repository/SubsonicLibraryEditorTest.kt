package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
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
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** 改动都发给一台内存里的假服务器，断言的是服务器最后的内容，而不只是发出的参数 */
class SubsonicLibraryEditorTest {
    private val profile = SubsonicProfile("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/", "me")
    private val playlist = ServerAlbum(profile.id, "pl-1", "List", "me", null, 0, kind = ServerCollectionKind.PLAYLIST)

    private inner class FakeServer {
        val rows = mutableListOf<String>()
        val starred = linkedSetOf<String>()
        val requests = mutableListOf<HttpUrl>()
        var name = "List"
        var public = false
        var owner = "me"
        var readonly: Boolean? = null
        var rating = 0
        var exists = true
        var failReads = false
        var failing: String? = null
        var failAfterWrites = Int.MAX_VALUE
        var version: String? = null
        var hidden = 0
        val unknown = mutableSetOf<String>()
        var refusesUnknown = false
        var emptyCreate = false
        val older = mutableListOf<String>()
        var beforeAnswer: (method: String) -> Unit = {}

        fun writes() = requests.filterNot { it.method().startsWith("get") }

        fun answer(url: HttpUrl): String {
            requests += url
            val method = url.method()
            beforeAnswer(method)
            if (failReads && method.startsWith("get") || method == failing || writes().size > failAfterWrites) return failure(0)
            return when (method) {
                "star" -> {
                    // 和 Airsonic-Advanced 一样，遇到没有的歌就停下，前面的已经写进去了
                    val ids = url.queryParameterValues("id").filterNotNull()
                    val known = ids.takeWhile { it !in unknown || !refusesUnknown }
                    starred += known - unknown
                    if (known.size < ids.size) failure(70) else ok("")
                }
                "unstar" -> ok("").also { starred -= url.queryParameterValues("id").filterNotNull().toSet() }
                "setRating" -> ok("").also { rating = requireNotNull(url.queryParameter("rating")).toInt() }
                "getSong" -> url.queryParameter("id").let { id ->
                    if (id in unknown) failure(70)
                    else ok(""""song":{"id":"$id","title":"T","userRating":$rating${if (id in starred) ""","starred":"2026-12-23T00:00:00Z"""" else ""}}""")
                }
                "getStarred2" -> ok(""""starred2":{"song":[${starred.joinToString { """{"id":"$it","title":"$it"}""" }}]}""")
                "getPlaylists" -> ok(""""playlists":{"playlist":[${(older + if (exists) listOf(header() + "}") else emptyList()).joinToString()}]}""")
                "getPlaylist" -> ok(""""playlist":${header()},"entry":[${rows.joinToString { """{"id":"$it","title":"$it"}""" }}]}""")
                "createPlaylist" -> {
                    name = requireNotNull(url.queryParameter("name"))
                    exists = true
                    rows += url.queryParameterValues("songId").filterNotNull()
                    if (emptyCreate) ok("") else ok(""""playlist":${header()}}""")
                }
                "updatePlaylist" -> {
                    url.queryParameter("name")?.let { name = it }
                    url.queryParameter("public")?.let { public = it.toBoolean() }
                    rows += url.queryParameterValues("songIdToAdd").filterNotNull() - unknown
                    // 和真服务器一样，一次请求里的行号都按请求前的列表计算
                    val removed = url.queryParameterValues("songIndexToRemove").filterNotNull().map(String::toInt).toSet()
                    val kept = rows.filterIndexed { index, _ -> index !in removed }
                    rows.clear()
                    rows += kept
                    ok("")
                }
                "deletePlaylist" -> ok("").also { exists = false }
                else -> error("Unexpected request $method")
            }
        }

        private fun header() = """{"id":"pl-1","name":"$name","owner":"$owner","public":$public,"songCount":${rows.size + hidden}""" +
            readonly?.let { ""","readonly":$it""" }.orEmpty()
        private fun ok(body: String) = """{"subsonic-response":{"status":"ok"${version?.let { ""","type":"navidrome","serverVersion":"$it"""" }.orEmpty()}${if (body.isEmpty()) "" else ",$body"}}}"""
        private fun failure(code: Int) = """{"subsonic-response":{"status":"failed","error":{"code":$code,"message":"no"}}}"""
    }

    private fun HttpUrl.method() = encodedPath.substringAfterLast('/').removeSuffix(".view")

    private fun repository(server: FakeServer, scope: CoroutineScope): SubsonicRepository {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        `when`(accounts.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "test-password"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(server.answer(chain.request().url).toResponseBody("application/json".toMediaType())).build()
        }.build()
        return SubsonicRepository(accounts, SubsonicClient(client), SubsonicBrowseCache(scope = scope, now = { 1_000L }))
    }

    private fun song(id: String, profileId: String = profile.id) = ServerSongRef(profileId, id).let { ref ->
        SongItem(id = ref.numericId, name = id, artist = "", album = "", albumId = 0L, durationMs = 1L, coverUrl = null,
            mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
    }

    @Test fun `starring many songs is split into requests and the favorites page shows the result`() = runTest {
        val server = FakeServer()
        val repo = repository(server, backgroundScope)
        val ids = (1..205).map { "song & $it" }
        val change = backgroundScope.async { repo.editor.changes.first() }
        runCurrent()

        repo.editor.setStarred(profile.id, ids + ids.first(), true)

        assertEquals(ids.toSet(), server.starred)
        assertEquals(listOf(100, 100, 5), server.writes().map { it.queryParameterValues("id").size })
        assertEquals(205, repo.catalog(profile.id, ServerLibraryCategory.FAVORITES).songs.size)
        assertEquals(ServerLibraryChange(profile.id, ServerLibraryCategory.FAVORITES), change.await())

        repo.editor.setStarred(profile.id, ids.drop(1), false)
        assertEquals(setOf(ids.first()), server.starred)
    }

    @Test fun `a song that is gone does not keep the others from being starred`() = runTest {
        val server = FakeServer().apply { unknown += "gone"; refusesUnknown = true }
        repository(server, backgroundScope).editor.setStarred(profile.id, listOf("a", "gone", "b"), true)
        assertEquals(setOf("a", "b"), server.starred)
    }

    @Test fun `only a song that is still there and has no star counts as unstarred`() = runTest {
        val server = FakeServer().apply { unknown += "gone"; starred += "a" }
        val editor = repository(server, backgroundScope).editor
        assertEquals(listOf(false, true, false), listOf("a", "b", "gone").map { editor.isUnstarred(ServerSongRef(profile.id, it)) })
        server.failReads = true
        assertTrue(runCatching { editor.isUnstarred(ServerSongRef(profile.id, "b")) }.isFailure)
    }

    @Test fun `nothing to star sends nothing`() = runTest {
        val server = FakeServer()
        repository(server, backgroundScope).editor.setStarred(profile.id, emptyList(), true)
        assertTrue(server.requests.isEmpty())
    }

    @Test fun `rating is read from and written to the server`() = runTest {
        val server = FakeServer()
        val editor = repository(server, backgroundScope).editor
        val ref = ServerSongRef(profile.id, "a")

        assertEquals(0, editor.rating(ref))
        editor.setRating(ref, 4)
        assertEquals(4, editor.rating(ref))
        try {
            editor.setRating(ref, 6)
            fail("Rating above five must be rejected")
        } catch (_: IllegalArgumentException) {
            assertEquals(4, server.rating)
        }
    }

    @Test fun `creating a playlist adds only songs of that server`() = runTest {
        val server = FakeServer()
        val repo = repository(server, backgroundScope)
        val other = song("elsewhere", "0a8a8fc4-1e35-4b5a-884d-8bb2423cc791")
        val songs = (1..130).map { song("s$it") }

        repo.editor.createPlaylist(profile.id, "  通勤 & 路上 ", listOf(other) + songs + songs.first())

        assertEquals("通勤 & 路上", server.name)
        assertEquals((1..130).map { "s$it" }, server.rows)
        assertEquals(listOf("通勤 & 路上"), repo.catalog(profile.id, ServerLibraryCategory.PLAYLISTS).albums.map { it.name })
    }

    @Test fun `a blank playlist name never reaches the server`() = runTest {
        val server = FakeServer()
        try {
            repository(server, backgroundScope).editor.createPlaylist(profile.id, "  ")
            fail("Blank name must be rejected")
        } catch (_: IllegalArgumentException) {
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test fun `songs already in the playlist are not added twice`() = runTest {
        val server = FakeServer().apply { rows += listOf("a", "b") }
        val editor = repository(server, backgroundScope).editor

        assertEquals(1, editor.addToPlaylist(playlist, listOf(song("b"), song("c"), song("c"))))
        assertEquals(listOf("a", "b", "c"), server.rows)
        assertEquals(0, editor.addToPlaylist(playlist, listOf(song("a"))))
        assertEquals(1, server.writes().size)
    }

    @Test fun `songs the server leaves out are not counted as added`() = runTest {
        val server = FakeServer().apply { unknown += listOf("x", "y") }
        val editor = repository(server, backgroundScope).editor
        assertEquals(1, editor.addToPlaylist(playlist, listOf(song("x"), song("a"))))
        val error = runCatching { editor.addToPlaylist(playlist, listOf(song("x"), song("y"))) }.exceptionOrNull()
        assertEquals(SubsonicFailureKind.NOT_FOUND, (error as SubsonicException).kind)
        assertEquals(listOf("a"), server.rows)
    }

    @Test fun `an old playlist of the same name is never taken for the new one`() = runTest {
        // 旧版协议新建后不给出歌单，目录里还有一个更早的同名歌单
        val server = FakeServer().apply { emptyCreate = true; exists = false; older += """{"id":"pl-0","name":"Long","owner":"me","songCount":1}""" }
        val editor = repository(server, backgroundScope).editor
        editor.createPlaylist(profile.id, "Long", (1..130).map { song("s$it") })
        assertEquals(130, server.rows.size)
        assertEquals(listOf("pl-1"), server.writes().mapNotNull { it.queryParameter("playlistId") })

        // 新歌单没有出现在目录里时，不能动旧的
        server.beforeAnswer = { method -> if (method == "getPlaylists") server.exists = false }
        assertTrue(runCatching { editor.createPlaylist(profile.id, "Long", (1..130).map { song("t$it") }) }.isFailure)
        assertEquals(listOf("pl-1"), server.writes().mapNotNull { it.queryParameter("playlistId") + it.queryParameter("id").orEmpty() }.filter { it.startsWith("pl") })

        // 一次就写完的歌单不需要认出它
        editor.createPlaylist(profile.id, "Short", listOf(song("a")))
        assertTrue("a" in server.rows)
    }

    @Test fun `a long removal looks again before every request`() = runTest {
        val gone = (1..100).map { "x$it" }
        val server = FakeServer().apply { rows += listOf("a", "b", "c") + gone }
        var writes = 0
        // 第一批之后，另一台设备移走了最前面的一首
        server.beforeAnswer = { method -> if (method == "getPlaylist" && writes == 1) { server.rows -= "a"; writes++ } else if (method == "updatePlaylist") writes++ }
        repository(server, backgroundScope).editor.removeFromPlaylist(playlist, (gone + "b").map { song(it) })
        assertEquals(listOf("c"), server.rows)
    }

    @Test fun `a server that ignores removals is not asked for ever`() = runTest {
        val server = FakeServer().apply { rows += (1..150).map { "x$it" } }
        val all = server.rows.toList()
        server.beforeAnswer = { method -> if (method == "getPlaylist") { server.rows.clear(); server.rows += all } }
        repository(server, backgroundScope).editor.removeFromPlaylist(playlist, all.map { song(it) })
        assertEquals(1, server.writes().size)
    }

    @Test fun `removing songs drops every copy and keeps the rest in order`() = runTest {
        val expected = (0 until 300).map { "keep-$it" }
        val server = FakeServer().apply { expected.forEach { rows += listOf(it, "gone") } }
        val repo = repository(server, backgroundScope)
        val change = backgroundScope.async { repo.editor.changes.first() }
        runCurrent()

        assertEquals(300, repo.editor.removeFromPlaylist(playlist, listOf(song("gone"), song("missing"))))

        assertEquals(expected, server.rows)
        assertEquals(3, server.writes().size)
        assertEquals("pl-1", change.await().playlistId)
        assertEquals(0, repo.editor.removeFromPlaylist(playlist, listOf(song("gone"))))
        assertEquals(3, server.writes().size)
    }

    @Test fun `removing two songs at once removes exactly those two`() = runTest {
        val server = FakeServer().apply { rows += listOf("a", "b", "c") }
        val editor = repository(server, backgroundScope).editor

        listOf("a", "b").map { id -> async { editor.removeFromPlaylist(playlist, listOf(song(id))) } }.awaitAll()

        assertEquals(listOf("c"), server.rows)
    }

    @Test fun `nothing is removed when the server counts songs it does not show`() = runTest {
        val server = FakeServer().apply { rows += listOf("a", "b"); version = "0.64.2 (abc)"; hidden = 1 }
        val editor = repository(server, backgroundScope).editor
        try {
            editor.removeFromPlaylist(playlist, listOf(song("b")))
            fail("Row numbers of this server point at other songs")
        } catch (error: SubsonicException) { assertEquals(SubsonicFailureKind.UNSUPPORTED, error.kind) }
        assertTrue(server.writes().isEmpty())

        server.version = null
        assertTrue(runCatching { editor.removeFromPlaylist(playlist, listOf(song("b"))) }.isFailure)
        // 目录里没有这个歌单，不知道总数，也不能冒险
        server.hidden = 0
        server.exists = false
        assertTrue(runCatching { editor.removeFromPlaylist(playlist, listOf(song("b"))) }.isFailure)
        assertTrue(server.writes().isEmpty())
        server.exists = true

        server.version = "0.66.0 (def)"
        assertEquals(1, editor.removeFromPlaylist(playlist, listOf(song("b"))))
        server.version = "0.64.2 (abc)"
        server.hidden = 0
        assertEquals(1, editor.removeFromPlaylist(playlist, listOf(song("a"))))
        assertTrue(server.rows.isEmpty())
    }

    @Test fun `a playlist that could not be filled is not left behind`() = runTest {
        val server = FakeServer().apply { failing = "updatePlaylist" }
        val repo = repository(server, backgroundScope)
        assertTrue(runCatching { repo.editor.createPlaylist(profile.id, "Long", (1..101).map { song("s$it") }) }.isFailure)
        assertFalse(server.exists)
        assertTrue(repo.catalog(profile.id, ServerLibraryCategory.PLAYLISTS).albums.isEmpty())
    }

    @Test fun `the songs of a playlist are reloaded even when the list of playlists is not`() = runTest {
        val server = FakeServer().apply { rows += listOf("a", "b"); version = "0.66.0 (def)" }
        val repo = repository(server, backgroundScope)
        val key = repo.playlistKey(profile.id, playlist.id)
        assertEquals(2, repo.browse(key).songs.size)
        server.failing = "getPlaylists"

        repo.editor.removeFromPlaylist(playlist, listOf(song("a")))

        assertEquals(listOf("b"), repo.browse(key).songs.map { it.name })
    }

    @Test fun `pages hear about the part of a long change that got through`() = runTest {
        val server = FakeServer().apply { failAfterWrites = 1 }
        val repo = repository(server, backgroundScope)
        val change = backgroundScope.async { repo.editor.changes.first() }
        runCurrent()

        assertTrue(runCatching { repo.editor.setStarred(profile.id, (1..150).map { "s$it" }, true) }.isFailure)

        assertEquals(100, server.starred.size)
        assertEquals(ServerLibraryCategory.FAVORITES, change.await().category)
        server.failAfterWrites = Int.MAX_VALUE
        assertEquals(100, repo.catalog(profile.id, ServerLibraryCategory.FAVORITES).songs.size)
    }

    @Test fun `renaming sharing and deleting reach the server`() = runTest {
        val server = FakeServer()
        val repo = repository(server, backgroundScope)

        repo.editor.renamePlaylist(playlist, " 新名字 ")
        repo.editor.setPlaylistPublic(playlist, true)
        assertEquals("新名字", server.name)
        assertTrue(server.public)
        assertEquals(ServerPlaylistAccess(editable = true, public = true), repo.playlistAccess(playlist))

        repo.editor.deletePlaylist(playlist)
        assertFalse(server.exists)
        assertTrue(repo.catalog(profile.id, ServerLibraryCategory.PLAYLISTS).albums.isEmpty())
    }

    @Test fun `two names given in a row are saved and answered in that order`() = runTest {
        val server = FakeServer()
        val editor = repository(server, backgroundScope).editor
        val answered = mutableListOf<String>()

        listOf("A", "B").map { name -> async { editor.renamePlaylist(playlist, name); answered += name } }.awaitAll()

        assertEquals(listOf("A", "B"), answered)
        assertEquals("B", server.name)
        assertEquals(listOf("updatePlaylist", "getPlaylists", "updatePlaylist", "getPlaylists"), server.requests.map { it.method() })
    }

    @Test fun `only playlists the account can change are editable`() = runTest {
        val server = FakeServer()
        val repo = repository(server, backgroundScope)
        suspend fun editable(): Boolean? {
            repo.catalog(profile.id, ServerLibraryCategory.PLAYLISTS, force = true)
            return repo.playlistAccess(playlist)?.editable
        }

        assertNull(repo.playlistAccess(playlist))
        assertEquals(true, editable())
        server.owner = "ME"
        assertEquals(true, editable())
        server.owner = "other"
        assertEquals(false, editable())
        // 智能歌单属于自己也不能改；管理员可以改别人的歌单，以服务器给的标记为准
        server.owner = "me"
        server.readonly = true
        assertEquals(false, editable())
        server.owner = "other"
        server.readonly = false
        assertEquals(true, editable())
    }

    @Test fun `a write that succeeded is not reported as failed when the reload fails`() = runTest {
        val server = FakeServer()
        val repo = repository(server, backgroundScope)
        server.failReads = true
        repo.editor.renamePlaylist(playlist, "Renamed")
        assertEquals("Renamed", server.name)
    }

    @Test fun `a rejected write is reported`() = runTest {
        val server = FakeServer().apply { failReads = true }
        try {
            repository(server, backgroundScope).editor.addToPlaylist(playlist, listOf(song("a")))
            fail("An unreadable playlist must not be changed blindly")
        } catch (_: SubsonicException) {
            assertTrue(server.writes().isEmpty())
        }
    }
}
