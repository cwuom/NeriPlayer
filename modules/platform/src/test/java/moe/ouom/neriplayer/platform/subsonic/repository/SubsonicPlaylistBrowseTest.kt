package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRecord
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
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
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class SubsonicPlaylistBrowseTest {
    private val profile = SubsonicProfile("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/", "user")

    private fun repository(cache: SubsonicBrowseCache, handler: (HttpUrl) -> String): SubsonicRepository {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        `when`(accounts.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "test-password"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"subsonic-response":{"status":"ok",${handler(chain.request().url)}}}"""
                    .toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return SubsonicRepository(accounts, SubsonicClient(client), cache)
    }

    private fun cache(scope: CoroutineScope, now: () -> Long = { 1_000L }) = SubsonicBrowseCache(scope = scope, now = now)

    private fun songIds(page: ServerBrowsePage) = page.songs.map { requireNotNull(ServerSongRef.from(it)).songId }

    @Test fun `playlist catalog reads every visible playlist with its owner and size`() = runTest {
        val repo = repository(cache(backgroundScope)) { url ->
            assertEquals("/rest/getPlaylists.view", url.encodedPath)
            """"playlists":{"playlist":[
                {"id":"pl / 中文","name":"通勤","owner":"me","songCount":5,"coverArt":"pl-1"},
                {"id":"pl-2","name":"Shared","owner":"other","public":true},
                {"id":"pl-2","name":"Shared","owner":"other","public":true}]}"""
        }
        val key = repo.catalogKey(profile.id, ServerLibraryCategory.PLAYLISTS)
        val page = repo.catalog(profile.id, ServerLibraryCategory.PLAYLISTS)

        assertTrue(key.isCatalog)
        assertTrue(key.persistent)
        assertEquals(listOf("pl / 中文", "pl-2"), page.albums.map { it.id })
        val first = page.albums.first()
        assertEquals(ServerAlbum(profile.id, "pl / 中文", "通勤", "me", first.coverUrl, 5, kind = ServerCollectionKind.PLAYLIST), first)
        assertTrue(requireNotNull(first.coverUrl).contains("id=pl-1"))
        assertEquals(null, page.albums.last().coverUrl)
    }

    @Test fun `empty server returns empty playlists and favorites instead of an error`() = runTest {
        val repo = repository(cache(backgroundScope)) { url ->
            if (url.encodedPath.endsWith("getPlaylists.view")) """"playlists":{}""" else """"starred2":{}"""
        }
        assertTrue(repo.catalog(profile.id, ServerLibraryCategory.PLAYLISTS).albums.isEmpty())
        assertTrue(repo.catalog(profile.id, ServerLibraryCategory.FAVORITES).songs.isEmpty())
    }

    @Test fun `playlist songs keep server order and a repeated song appears once`() = runTest {
        val repo = repository(cache(backgroundScope)) { url ->
            assertEquals("/rest/getPlaylist.view", url.encodedPath)
            assertEquals("same-id", url.queryParameter("id"))
            """"playlist":{"id":"same-id","entry":[{"id":"c","title":"C"},{"id":"a","title":"A"},{"id":"c","title":"C"},{"id":"b","title":"B"}]}"""
        }
        val playlist = ServerAlbum(profile.id, "same-id", "List", "me", null, 4, kind = ServerCollectionKind.PLAYLIST)
        val page = repo.browse(repo.songsKey(playlist))

        assertEquals(listOf("c", "a", "b"), songIds(page))
    }

    @Test fun `playlist and album with the same id do not share a snapshot`() = runTest {
        val repo = repository(cache(backgroundScope)) { url ->
            if (url.encodedPath.endsWith("getPlaylist.view")) """"playlist":{"id":"same","entry":[{"id":"from-playlist"}]}"""
            else """"album":{"id":"same","song":[{"id":"from-album"}]}"""
        }
        val album = ServerAlbum(profile.id, "same", "Same", "", null, 1)
        assertEquals(listOf("from-album"), songIds(repo.browse(repo.songsKey(album))))
        assertEquals(listOf("from-playlist"), songIds(repo.browse(repo.songsKey(album.copy(kind = ServerCollectionKind.PLAYLIST)))))
    }

    @Test fun `a playlist answer for another id is rejected`() = runTest {
        val repo = repository(cache(backgroundScope)) { """"playlist":{"id":"other","entry":[]}""" }
        try {
            repo.browse(repo.playlistKey(profile.id, "wanted"))
            fail("Mismatched playlist must be rejected")
        } catch (expected: SubsonicException) {
            assertFalse(expected.message.orEmpty().contains("other"))
        }
    }

    @Test fun `favorites keep the server order of starred songs`() = runTest {
        val repo = repository(cache(backgroundScope)) { url ->
            assertEquals("/rest/getStarred2.view", url.encodedPath)
            """"starred2":{"artist":[{"id":"ar","name":"Artist"}],"album":[{"id":"al","name":"Album"}],
                "song":[{"id":"newest","title":"New","starred":"2026-01-02T00:00:00Z"},{"id":"oldest","title":"Old","starred":"2026-01-01T00:00:00Z"}]}"""
        }
        val page = repo.catalog(profile.id, ServerLibraryCategory.FAVORITES)
        assertEquals(listOf("newest", "oldest"), songIds(page))
        assertTrue(page.albums.isEmpty())
        assertTrue(page.artists.isEmpty())
    }

    @Test fun `changes made in another client show up after a minute while albums stay cached for a day`() = runTest {
        var now = 1_000L
        val requests = mutableListOf<String>()
        val repo = repository(cache(backgroundScope) { now }) { url ->
            requests += url.pathSegments.last()
            when (url.pathSegments.last()) {
                "getPlaylists.view" -> """"playlists":{"playlist":[{"id":"p${requests.size}"}]}"""
                "getStarred2.view" -> """"starred2":{"song":[{"id":"s${requests.size}"}]}"""
                else -> """"albumList2":{"album":[{"id":"album"}]}"""
            }
        }
        val categories = listOf(ServerLibraryCategory.PLAYLISTS, ServerLibraryCategory.FAVORITES, ServerLibraryCategory.ALBUMS)
        categories.forEach { repo.catalog(profile.id, it) }
        now += 59_999L
        categories.forEach { repo.catalog(profile.id, it) }
        assertEquals(3, requests.size)
        now += 1L
        categories.forEach { repo.catalog(profile.id, it) }
        assertEquals(listOf("getPlaylists.view", "getStarred2.view"), requests.drop(3))
    }

    @Test fun `playlist favorite and playlist song snapshots survive the Room adapter`() = runTest {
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
        val ref = ServerSongRef(profile.id, "track / 中文")
        val song = SongItem(ref.numericId, "Track", "Artist", "Album", 0, 123_000, null,
            mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
        val songs = ServerBrowsePage(songs = listOf(song), savedAtMs = 100)
        val playlists = ServerBrowsePage(savedAtMs = 100,
            albums = listOf(ServerAlbum(profile.id, "pl / 中文", "List", "me", "cover", 7, kind = ServerCollectionKind.PLAYLIST)))
        val base = ServerBrowseKey(profile.id, profile.revision, "", size = 500)
        val pages = mapOf(
            base.copy(kind = PLAYLIST_CATALOG_KIND) to playlists,
            base.copy(kind = FAVORITE_CATALOG_KIND) to songs,
            base.copy(kind = ServerCollectionKind.PLAYLIST.browseKind, value = "pl / 中文") to songs
        )
        pages.forEach { (key, page) -> store.write(key, page) }
        pages.forEach { (key, page) -> assertEquals(key.kind, page, store.read(key)) }
    }

    @Test fun `playlists longer than the normal response limit still load`() = runTest {
        val padding = "x".repeat(1_000)
        val entries = (0 until 5_000).joinToString(",") { """{"id":"s$it","comment":"$padding"}""" }
        val repo = repository(cache(backgroundScope)) { url ->
            if (url.encodedPath.endsWith("getPlaylist.view")) """"playlist":{"id":"big","entry":[$entries]}"""
            else """"album":{"id":"big","song":[$entries]}"""
        }
        assertEquals(5_000, repo.browse(repo.playlistKey(profile.id, "big")).songs.size)
        try {
            repo.browse(repo.browseKey(profile.id, albumId = "big"))
            fail("Other responses keep the 4 MiB limit")
        } catch (_: SubsonicException) { }
    }
}
