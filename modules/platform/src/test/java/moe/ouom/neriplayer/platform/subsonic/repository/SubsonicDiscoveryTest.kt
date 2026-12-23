package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRecord
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class SubsonicDiscoveryTest {
    private val profile = SubsonicProfile("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/", "user")

    private fun HttpUrl.method() = encodedPath.substringAfterLast('/').removeSuffix(".view")

    private fun repository(scope: CoroutineScope, handler: (HttpUrl) -> String): SubsonicRepository {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        `when`(accounts.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "test-password"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"subsonic-response":{"status":"ok",${handler(chain.request().url)}}}"""
                    .toResponseBody("application/json".toMediaType())).build()
        }.build()
        return SubsonicRepository(accounts, SubsonicClient(client), SubsonicBrowseCache(scope = scope, now = { 1_000L }))
    }

    private fun songIds(songs: List<SongItem>) = songs.map { requireNotNull(ServerSongRef.from(it)).songId }

    private fun entries(from: Int, count: Int) = (from until from + count).joinToString { """{"id":"s$it","title":"$it"}""" }

    @Test fun `genres are listed by name and empty ones are left out`() = runTest {
        val repo = repository(backgroundScope) { url ->
            assertEquals("getGenres", url.method())
            """"genres":{"genre":[{"value":"J-Pop / 流行","songCount":12,"albumCount":2},{"value":"Empty","songCount":0},
                {"value":"","songCount":3},{"value":"J-Pop / 流行","songCount":12}]}"""
        }
        val page = repo.catalog(profile.id, ServerLibraryCategory.GENRES)
        assertEquals(listOf(ServerAlbum(profile.id, "J-Pop / 流行", "J-Pop / 流行", "", null, 12, ServerCollectionKind.GENRE)), page.albums)
    }

    @Test fun `a genre with more songs than one response holds is read to the end`() = runTest {
        val offsets = mutableListOf<Int>()
        val repo = repository(backgroundScope) { url ->
            assertEquals("getSongsByGenre", url.method())
            assertEquals("J-Pop / 流行", url.queryParameter("genre"))
            val offset = requireNotNull(url.queryParameter("offset")).toInt().also(offsets::add)
            """"songsByGenre":{"song":[${entries(offset, (1_100 - offset).coerceIn(0, 500))}]}"""
        }
        val genre = ServerAlbum(profile.id, "J-Pop / 流行", "J-Pop / 流行", "", null, 1_100, ServerCollectionKind.GENRE)
        assertEquals((0 until 1_100).map { "s$it" }, songIds(repo.browse(repo.songsKey(genre)).songs))
        assertEquals(listOf(0, 500, 1_000), offsets.take(3))
    }

    @Test fun `top songs are asked for by artist name and do not mix with an album of the same id`() = runTest {
        val repo = repository(backgroundScope) { url ->
            when (url.method()) {
                "getTopSongs" -> """"topSongs":{"song":[{"id":"top-${url.queryParameter("artist")}-${url.queryParameter("id")}"}]}"""
                else -> """"album":{"id":"ar-1","song":[{"id":"from-album"}]}"""
            }
        }
        val top = ServerAlbum(profile.id, "ar-1", "Aimer", "", null, 1, ServerCollectionKind.TOP_SONGS)
        assertEquals(listOf("top-Aimer-ar-1"), songIds(repo.browse(repo.songsKey(top)).songs))
        assertEquals(listOf("top-Aimer-ar-2"), songIds(repo.browse(repo.songsKey(top.copy(id = "ar-2"))).songs))
        assertEquals(listOf("from-album"), songIds(repo.browse(repo.songsKey(top.copy(kind = ServerCollectionKind.ALBUM))).songs))
    }

    @Test fun `a server without external services gives empty similar songs and artist info`() = runTest {
        val repo = repository(backgroundScope) { url ->
            if (url.method() == "getArtistInfo2") """"artistInfo2":{}""" else """"similarSongs":{},"similarSongs2":{}"""
        }
        assertTrue(repo.similarSongs(profile.id, "song").isEmpty())
        assertTrue(repo.similarSongs(profile.id, "artist", artist = true).isEmpty())
        assertEquals(ServerArtistInfo("", emptyList()), repo.artistInfo(ServerArtist(profile.id, "ar", "Artist", null, 1)))
    }

    @Test fun `similar songs of an album start from one of its songs`() = runTest {
        // 专辑和歌曲各自编号的服务器上，专辑的编号 7 可能是另一首歌
        val repo = repository(backgroundScope) { url ->
            if (url.method() == "getAlbum") """"album":{"id":"7","song":[{"id":"s1"},{"id":"s2"}]}"""
            else """"similarSongs":{"song":[{"id":"${url.queryParameter("id")}"},{"id":"like-${url.queryParameter("id")}"}]}"""
        }
        val album = ServerAlbum(profile.id, "7", "Album", "", null, 2)
        assertEquals(listOf("like-s1"), songIds(repo.similarSongs(album)))
        assertTrue(repository(backgroundScope) { """"album":{"id":"7"}""" }.similarSongs(album).isEmpty())
    }

    @Test fun `artist info keeps readable text and the similar artists of this library`() = runTest {
        val repo = repository(backgroundScope) { url ->
            assertEquals("ar", url.queryParameter("id"))
            """"artistInfo2":{"biography":"Rock &amp; roll<br>since <b>1990</b>. <a href=\"https://example.test\">Read more</a>",
                "similarArtist":[{"id":"b","name":"B","albumCount":3},{"id":"b","name":"B"}]}"""
        }
        val info = repo.artistInfo(ServerArtist(profile.id, "ar", "Artist", null, 1))
        assertEquals("Rock & roll\nsince 1990.", info.biography)
        assertEquals(listOf(ServerArtist(profile.id, "b", "B", null, 3)), info.similar)
    }

    @Test fun `escaped markup in a biography is shown as text`() {
        assertEquals("a &lt;b&gt; \"c\"", plainBiography("<p>a &amp;lt;b&amp;gt; &quot;c&quot;</p>"))
        assertEquals("", plainBiography(" <a href='x'>Read more</a> "))
    }

    @Test fun `starring an album and an artist uses their own parameters and refreshes the favorites`() = runTest {
        val starred = linkedSetOf<String>()
        val repo = repository(backgroundScope) { url ->
            fun ids() = listOf("id", "albumId", "artistId").flatMap { name -> url.queryParameterValues(name).map { "$name=$it" } }
            when (url.method()) {
                "star" -> """"ok":true""".also { starred += ids() }
                "unstar" -> """"ok":true""".also { starred -= ids().toSet() }
                else -> {
                    fun rows(name: String) = starred.filter { it.startsWith("$name=") }
                        .joinToString { """{"id":"${it.substringAfter('=')}","name":"N"}""" }
                    """"starred2":{"album":[${rows("albumId")}],"artist":[${rows("artistId")}]}"""
                }
            }
        }
        val album = ServerAlbum(profile.id, "same", "Album", "", null, 1)
        val artist = ServerArtist(profile.id, "same", "Artist", null, 1)
        assertFalse(repo.editor.isStarred(album))
        assertFalse(repo.editor.isStarred(artist))

        repo.editor.setStarred(album, true)
        assertEquals(setOf("albumId=same"), starred)
        assertTrue(repo.editor.isStarred(album))
        assertFalse(repo.editor.isStarred(artist))

        repo.editor.setStarred(artist, true)
        repo.editor.setStarred(album, false)
        assertEquals(setOf("artistId=same"), starred)
        assertFalse(repo.editor.isStarred(album))
        assertTrue(repo.editor.isStarred(artist))
    }

    @Test fun `genre and favorite snapshots survive the Room adapter`() = runTest {
        val stored = mutableMapOf<String, PlatformPlaylistCacheRecord>()
        val storage = mock(PlatformPlaylistCacheRoomStore::class.java) { invocation ->
            when (invocation.method.name) {
                "replace", "replaceBounded" -> {
                    val record = invocation.arguments[0] as PlatformPlaylistCacheRecord
                    stored[record.cacheKey] = record
                }
                "read" -> stored[invocation.arguments[1]]
                else -> null
            }
        }
        val store = SubsonicBrowseRoomStore(storage)
        val ref = ServerSongRef(profile.id, "track")
        val songs = ServerBrowsePage(savedAtMs = 100, songs = listOf(SongItem(ref.numericId, "Track", "Artist", "Album", 0, 123_000, null,
            mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)))
        fun albums(kind: ServerCollectionKind) = ServerBrowsePage(savedAtMs = 100,
            albums = listOf(ServerAlbum(profile.id, "id / 中文", "Name", "", null, 7, kind)))
        val base = ServerBrowseKey(profile.id, profile.revision, "", size = 500)
        val pages = mapOf(
            base.copy(kind = GENRE_CATALOG_KIND) to albums(ServerCollectionKind.GENRE),
            base.copy(kind = FAVORITE_ALBUM_CATALOG_KIND) to albums(ServerCollectionKind.ALBUM),
            base.copy(kind = FAVORITE_ARTIST_CATALOG_KIND) to
                ServerBrowsePage(savedAtMs = 100, artists = listOf(ServerArtist(profile.id, "ar", "Artist", null, 2))),
            base.copy(kind = ServerCollectionKind.GENRE.browseKind, value = "J-Pop") to songs,
            base.copy(kind = ServerCollectionKind.TOP_SONGS.browseKind, value = "Artist") to songs
        )
        pages.forEach { (key, page) -> store.write(key, page) }
        pages.forEach { (key, page) -> assertEquals(key.kind, page, store.read(key)) }
    }
}
