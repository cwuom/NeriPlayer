package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRecord
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicCredentials
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class SubsonicRadioTest {
    private val profile = SubsonicProfile("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/", "user")
    private val requests = mutableListOf<HttpUrl>()
    private var stations = station("a / 1", "Night", "https://radio.test/live", site = "https://www.night.test/about")
    private var playlistFile = ""
    private var movedTo: HttpUrl? = null

    private fun station(id: String, name: String, stream: String, site: String = "") =
        """{"id":"$id","name":"$name","streamUrl":"$stream","homePageUrl":"$site","coverArt":""}"""

    private fun repository(scope: CoroutineScope): SubsonicRepository {
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(profile)))
        `when`(accounts.profile(profile.id)).thenReturn(profile)
        `when`(accounts.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "test-password"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            requests += url
            val body = if (url.host != "example.test") playlistFile else
                """{"subsonic-response":{"status":"ok","internetRadioStations":{${if (stations.isEmpty()) "" else
                    """"internetRadioStation":[$stations]"""}}}}"""
            val answered = movedTo?.takeIf { url.host != "example.test" }?.let { chain.request().newBuilder().url(it).build() }
            Response.Builder().request(answered ?: chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("text/plain".toMediaType())).build()
        }.build()
        return SubsonicRepository(accounts, SubsonicClient(client), SubsonicBrowseCache(scope = scope))
    }

    private suspend fun SubsonicRepository.stations() = catalog(profile.id, ServerLibraryCategory.RADIO).songs

    @Test fun `stations are listed with their website and are no songs of the library`() = runTest {
        stations += "," + station("b", "", "http://stream.test:8000/x")
        val (first, second) = repository(backgroundScope).stations()
        assertEquals(listOf("Night", "www.night.test"), listOf(first.name, first.artist))
        assertEquals(listOf("b", "stream.test"), listOf(second.name, second.artist))
        assertEquals(ServerRadioRef(profile.id, "a / 1"), ServerRadioRef.from(first))
        assertTrue(first.isServerSong())
        assertNull(ServerSongRef.from(first))
    }

    @Test fun `a server without stations gives an empty list`() = runTest {
        stations = ""
        assertTrue(repository(backgroundScope).stations().isEmpty())
    }

    @Test fun `the current address of the station is played`() = runTest {
        val repository = repository(backgroundScope)
        val song = repository.stations().single()
        stations = station("a / 1", "Night", "https://radio.test/moved")
        val result = repository.playback(song) as SongUrlResult.Success
        assertEquals("https://radio.test/moved", result.url)
        assertNull(result.expectedContentLength)
        stations = ""
        assertEquals(SongUrlResult.Failure, repository.playback(song))
    }

    @Test fun `a playlist file is opened to find the stream, without account data`() = runTest {
        stations = station("p", "List", "https://files.test/list.PLS")
        playlistFile = "[playlist]\r\nNumberOfEntries=2\r\nFile1=http://files.test:8000/one\r\nTitle1=One\r\nFile2=http://files.test/two\r\n"
        val repository = repository(backgroundScope)
        val result = repository.playback(repository.stations().single())
        assertEquals("http://files.test:8000/one", (result as SongUrlResult.Success).url)
        assertTrue(requests.last().queryParameterNames.isEmpty())
        playlistFile = "[playlist]\r\nNumberOfEntries=0\r\n"
        assertEquals(SongUrlResult.Failure, repository.playback(repository.stations().single()))
    }

    @Test fun `a list of segments is played as it is and not as its first segment`() = runTest {
        stations = station("h", "HLS", "https://files.test/live.m3u")
        playlistFile = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nhttps://files.test/1.ts\n"
        val repository = repository(backgroundScope)
        val result = repository.playback(repository.stations().single()) as SongUrlResult.Success
        assertEquals("https://files.test/live.m3u" to "application/x-mpegURL", result.url to result.mimeType)
    }

    @Test fun `a relative address belongs to the place the list was read from`() = runTest {
        stations = station("r", "Relative", "https://radio.test/old/list.m3u")
        playlistFile = "#EXTM3U\n#EXTINF:-1,Live\nstream/live.mp3\n"
        val repository = repository(backgroundScope)
        val song = repository.stations().single()
        assertEquals("https://radio.test/old/stream/live.mp3", (repository.playback(song) as SongUrlResult.Success).url)
        movedTo = "https://cdn.test/new/list.m3u".toHttpUrl()
        assertEquals("https://cdn.test/new/stream/live.mp3", (repository.playback(song) as SongUrlResult.Success).url)
    }

    @Test fun `a station cannot point into the libraries of the app`() = runTest {
        val inside = "https://${ServerSongRef.RESOURCE_HOST}/v1/${profile.id}/stream/eA"
        val repository = repository(backgroundScope)
        val song = ServerRadioRef(profile.id, "i").toSong("I", "", null)
        stations = station("i", "I", inside)
        assertEquals(SongUrlResult.Failure, repository.playback(song))
        stations = station("i", "I", "https://files.test/list.m3u")
        playlistFile = inside
        assertEquals(SongUrlResult.Failure, repository.playback(song))
    }

    @Test fun `a station cannot borrow the YouTube sign-in of the app`() = runTest {
        val repository = repository(backgroundScope)
        for (address in listOf("http://www.youtube.com/live.pls", "https://music.youtube.com/live.mp3")) {
            stations = station("y", "Y", address)
            requests.clear()
            assertEquals(SongUrlResult.Failure, repository.playback(ServerRadioRef(profile.id, "y").toSong("Y", "", null)))
            assertTrue(requests.none { it.host.endsWith("youtube.com") })
        }
        stations = station("p", "P", "https://files.test/list.m3u")
        playlistFile = "http://www.youtube.com/live.mp3"
        assertEquals(SongUrlResult.Failure, repository.playback(ServerRadioRef(profile.id, "p").toSong("P", "", null)))
    }

    @Test fun `both kinds of playlist files are understood`() {
        val base = "https://files.test/radio/list".toHttpUrl()
        fun first(playlist: String) = firstStationStream(playlist, base)?.toString()
        assertEquals("https://a.test/x", first("#EXTM3U\n#EXTINF:-1,Name\nhttps://a.test/x\nhttps://a.test/y"))
        assertEquals("http://a.test/x", first("[playlist]\nfile1 = http://a.test/x"))
        assertEquals("http://a.test/x", first("File1=http://a.test/x\nTitle1=One"))
        assertEquals("https://files.test/radio/one.mp3", first("[playlist]\nTitle1=One\nFile1=one.mp3"))
        assertEquals("https://files.test/live", first("\uFEFF#EXTM3U\r\n\r\n/live\r\n"))
        assertEquals("https://a.test/x", first("intro.mp3\nhttps://a.test/x"))
        for (nothing in listOf("", "#EXTM3U\n", "[playlist]\nTitle1=One", "<html>", "rtsp://a.test/x", "C:\\music\\x.mp3")) assertNull(nothing, first(nothing))
    }

    @Test fun `a saved list of stations is read back the same`() = runTest {
        val stored = mutableMapOf<String, PlatformPlaylistCacheRecord>()
        val storage = mock(PlatformPlaylistCacheRoomStore::class.java) { invocation ->
            when (invocation.method.name) {
                "replace" -> (invocation.arguments[0] as PlatformPlaylistCacheRecord).let { stored[it.cacheKey] = it }
                "read" -> stored[invocation.arguments[1]]
                else -> null
            }
        }
        val key = ServerBrowseKey(profile.id, profile.revision, RADIO_CATALOG_KIND, size = 500)
        val page = ServerBrowsePage(savedAtMs = 100, songs = listOf(ServerRadioRef(profile.id, "a / 1").toSong("Night", "night.test", null)))
        SubsonicBrowseRoomStore(storage).let { store ->
            store.write(key, page)
            assertEquals(page, store.read(key))
        }
    }

    @Test fun `a damaged reference is not taken for a station`() {
        val song = ServerRadioRef(profile.id, "x").toSong("X", "", null)
        for (uri in listOf(null, "neri-server://${profile.id}/song/eA", "neri-server://${profile.id}/radio/", "neri-server://bad/radio/eA",
            "neri-server://${profile.id}/radio/eA/more")) assertNull(uri, ServerRadioRef.from(song.copy(mediaUri = uri)))
    }
}
