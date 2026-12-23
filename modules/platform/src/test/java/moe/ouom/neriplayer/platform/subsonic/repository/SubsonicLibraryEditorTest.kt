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
        val forbidden = mutableSetOf<String>()
        // 服务器停下时，反向代理对每个请求都答这个状态
        var gatewayStatus = 200
        // 反向代理接受的最长地址
        var longestAddress = Int.MAX_VALUE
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
                "star", "unstar" -> if (url.queryParameterValues("id").any { it in forbidden }) failure(50)
                else if (method == "unstar") {
                    val ids = url.queryParameterValues("id").filterNotNull().toSet()
                    starred -= ids
                    if (refusesUnknown && ids.any { it in unknown }) failure(70) else ok("")
                } else {
                    // 和 Airsonic-Advanced 一样，遇到没有的歌就停下，前面的已经写进去了
                    val ids = url.queryParameterValues("id").filterNotNull()
                    val known = ids.takeWhile { it !in unknown || !refusesUnknown }
                    starred += known - unknown
                    if (known.size < ids.size) failure(70) else ok("")
                }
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
            val url = chain.request().url
            val tooLong = url.toString().length > server.longestAddress
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (tooLong) 414 else server.gatewayStatus).message("OK")
                .body((if (tooLong) "" else server.answer(url)).toResponseBody("application/json".toMediaType())).build()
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
        assertEquals(ids, server.writes().flatMap { it.queryParameterValues("id") })
        assertTrue(server.writes().all { it.encodedQuery.orEmpty().length < 2_000 })
        assertEquals(205, repo.catalog(profile.id, ServerLibraryCategory.FAVORITES).songs.size)
        assertEquals(ServerLibraryChange(profile.id, ServerLibraryCategory.FAVORITES), change.await())

        repo.editor.setStarred(profile.id, ids.drop(1), false)
        assertEquals(setOf(ids.first()), server.starred)
    }

    @Test fun `a song that is gone does not keep the others from being starred`() = runTest {
        val server = FakeServer().apply { unknown += "gone"; refusesUnknown = true }
        val editor = repository(server, backgroundScope).editor
        assertEquals(ServerStarResult(unknown = setOf("gone")), editor.setStarred(profile.id, listOf("a", "gone", "b"), true))
        assertEquals(setOf("a", "b"), server.starred)
        assertEquals(ServerStarResult(unknown = setOf("gone")), editor.setStarred(profile.id, listOf("gone", "a"), false))
        assertEquals(setOf("b"), server.starred)
    }

    @Test fun `songs the account may not change are reported and the others are saved`() = runTest {
        val server = FakeServer().apply { forbidden += "locked"; starred += listOf("locked", "a") }
        val editor = repository(server, backgroundScope).editor
        assertEquals(ServerStarResult(refused = setOf("locked")), editor.setStarred(profile.id, listOf("locked", "a"), false))
        assertEquals(ServerStarResult(refused = setOf("locked")), editor.setStarred(profile.id, listOf("locked", "b"), true))
        assertEquals(setOf("locked", "b"), server.starred)
    }

    @Test fun `a server that refuses every song is not asked about each of them`() = runTest {
        val ids = (1..100).map { "s$it" }
        val server = FakeServer().apply { forbidden += ids }
        assertEquals(ServerStarResult(refused = ids.toSet()), repository(server, backgroundScope).editor.setStarred(profile.id, ids, true))
        assertTrue(server.writes().size < 30)
    }

    @Test fun `every answer is passed on at once and songs no longer wanted are left out`() = runTest {
        val server = FakeServer().apply { forbidden += "locked" }
        val repo = repository(server, backgroundScope)
        val accepted = mutableListOf<Set<String>>()
        val wanted = mutableSetOf("a", "b", "c", "locked")

        repo.editor.setStarred(profile.id, wanted.toList(), true, stillWanted = { ids -> ids.filter(wanted::contains) }) {
            accepted += it
            wanted -= setOf("a", "b", "c") - accepted.flatten()
            if (accepted.size == 1) server.failReads = true
        }

        // 第一次整批被拒绝后逐首写；第一首写成时其余的已经不要了
        assertEquals(1, accepted.size)
        assertEquals(accepted.single(), server.starred)
    }

    @Test fun `long song IDs are split into more requests`() = runTest {
        val server = FakeServer()
        val ids = (1..100).map { "%036d".format(it) }
        repository(server, backgroundScope).editor.setStarred(profile.id, ids, true)
        assertEquals(listOf(37, 37, 26), server.writes().map { it.queryParameterValues("id").size })
        assertEquals(ids.toSet(), server.starred)
    }

    @Test fun `the length of an address counts as it is sent`() = runTest {
        val server = FakeServer()
        val ids = (1..100).map { "A B C D E & $it" }
        repository(server, backgroundScope).editor.setStarred(profile.id, ids, true)
        assertEquals(ids.toSet(), server.starred)
        for (write in server.writes()) {
            val length = write.encodedQuery.orEmpty().split('&').filter { it.startsWith("id=") }.sumOf { it.length + 1 }
            assertTrue("$length", length <= 1_500)
        }
    }

    @Test fun `a proxy that takes only short addresses gets smaller requests`() = runTest {
        val server = FakeServer().apply { longestAddress = 700 }
        val ids = (1..40).map { "%036d".format(it) }
        val editor = repository(server, backgroundScope).editor
        val accepted = mutableListOf<String>()
        editor.setStarred(profile.id, ids, true) { accepted += it }
        assertEquals(ids.toSet(), server.starred)
        assertEquals(ids, accepted.sorted())

        // 有一首自己就太长，其他的照样写
        val long = "x".repeat(700)
        val result = editor.setStarred(profile.id, listOf("a", long, "b"), true)
        assertEquals(ServerStarResult(refused = setOf(long)), result)
        assertEquals(ids.toSet() + "a" + "b", server.starred)
    }

    @Test fun `the list read after a write is there without another request`() = runTest {
        val server = FakeServer()
        val repo = repository(server, backgroundScope)
        repo.editor.setStarred(profile.id, listOf("a"), true)
        val requests = server.requests.size
        assertEquals(listOf("a"), repo.catalog(profile.id, ServerLibraryCategory.FAVORITES).songs.map { it.name })
        assertEquals(requests, server.requests.size)

        // 写成了但没能重读，下一次必须重新问
        server.beforeAnswer = { method -> server.failReads = method != "star" }
        repo.editor.setStarred(profile.id, listOf("b"), true)
        server.beforeAnswer = {}
        server.failReads = false
        assertEquals(listOf("a", "b"), repo.catalog(profile.id, ServerLibraryCategory.FAVORITES).songs.map { it.name })
    }

    @Test fun `a song behind many refused ones gets its turn`() = runTest {
        val ids = (1..30).map { "s$it" }
        val server = FakeServer().apply { forbidden += ids - "s30" }
        val editor = repository(server, backgroundScope).editor
        var tries = 0
        while ("s30" !in server.starred && tries++ < 200) editor.setStarred(profile.id, ids, true)
        assertEquals(setOf("s30"), server.starred)
    }

    @Test fun `a gateway without its server is a failure and not an answer about songs`() = runTest {
        val server = FakeServer().apply { gatewayStatus = 404; starred += "a" }
        val editor = repository(server, backgroundScope).editor
        assertTrue(runCatching { editor.setStarred(profile.id, listOf("a"), false) }.isFailure)
        assertTrue(runCatching { editor.starOf(ServerSongRef(profile.id, "a")) }.isFailure)
    }

    @Test fun `only a song that is still there and has no star counts as unstarred`() = runTest {
        val server = FakeServer().apply { unknown += "gone"; starred += "a" }
        val editor = repository(server, backgroundScope).editor
        assertEquals(listOf(ServerSongStar.STARRED, ServerSongStar.UNSTARRED, ServerSongStar.GONE),
            listOf("a", "b", "gone").map { editor.starOf(ServerSongRef(profile.id, it)) })
        // 说不清的答复不能当成没有星标，连不上时要让整次同步停下
        server.failReads = true
        assertEquals(ServerSongStar.UNCLEAR, editor.starOf(ServerSongRef(profile.id, "b")))
        server.gatewayStatus = 503
        assertTrue(runCatching { editor.starOf(ServerSongRef(profile.id, "b")) }.isFailure)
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

        assertEquals(50, repo.editor.setStarred(profile.id, (1..150).map { "s$it" }, true).refused.size)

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
