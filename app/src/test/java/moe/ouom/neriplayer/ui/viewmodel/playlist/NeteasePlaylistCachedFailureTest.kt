package moe.ouom.neriplayer.ui.viewmodel.playlist

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
import moe.ouom.neriplayer.platform.netease.NeteasePlaylistCacheRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.NETEASE_FAN_RADAR_PLAYLIST_ID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Answers
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.data.model.playlist.PlaylistLoadFailure

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NeteasePlaylistCachedFailureTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val client = mock(NeteaseClient::class.java)
    private val cacheRepo = mock(NeteasePlaylistCacheRepository::class.java)
    private val playlistChanges = MutableSharedFlow<Long>()
    private val cookieFlow = MutableStateFlow(emptyMap<String, String>())
    private val cookieRepo = mock(NeteaseCookieRepository::class.java) { invocation ->
        when (invocation.method.name) {
            "getCookiesOnce" -> emptyMap<String, String>()
            "getCookieFlow" -> cookieFlow
            "withCurrentCookies" -> invocation.getArgument<(Map<String, String>) -> Any?>(0)(emptyMap())
            else -> Answers.RETURNS_DEFAULTS.answer(invocation)
        }
    }
    private val viewModels = mutableListOf<NeteaseCollectionDetailViewModel>()
    private val gates = mutableListOf<CompletableDeferred<Unit>>()

    @Before
    fun prepareMain() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        `when`(cacheRepo.read(41L, null)).thenReturn(cached())
    }

    @After
    fun closeOwnedResources() {
        try {
            gates.forEach { it.cancel() }
            runBlocking {
                viewModels.forEach { it.viewModelScope.cancel() }
                viewModels.forEach { it.viewModelScope.coroutineContext[Job]?.join() }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `playlist radar and album details parse off main and publish the original track order`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val radarId = NETEASE_FAN_RADAR_PLAYLIST_ID
        val songs = """[{"id":9,"name":"First"},{"id":3,"name":"Second"}]"""
        `when`(client.getPlaylistDetailCancellable(radarId)).thenReturn(
            """{"code":200,"playlist":{"id":$radarId,"name":"Detail","tracks":$songs}}"""
        )
        `when`(client.getRadarPlaylistMetadataCancellable(radarId)).thenReturn(
            """{"code":200,"playlist":{"id":$radarId,"name":"Fresh radar"}}"""
        )
        `when`(client.getAlbumDetail(41L)).thenReturn(
            """{"code":200,"album":{"id":41,"name":"Fresh album"},"songs":$songs}"""
        )
        val vm = NeteaseCollectionDetailViewModel(application, client, cookieRepo, cacheRepo, playlistChanges)
        try {
            // 构造拦截只作用于测试主线程，后台仍用真实的 JSON 解析器
            mockConstruction(JSONObject::class.java).use { mainJson ->
                vm.startPlaylist(playlist().copy(id = radarId))
                val radar = vm.uiState.first { !it.loading }
                assertEquals(0, mainJson.constructed().size)
                assertEquals("Fresh radar", radar.header?.name)
                assertEquals(listOf(9L, 3L), radar.tracks.map { it.id })

                vm.startAlbum(AlbumSummary(41L, "Album", "", 2))
                val album = vm.uiState.first { !it.loading }
                assertEquals(0, mainJson.constructed().size)
                assertEquals("Fresh album", album.header?.name)
                assertEquals(listOf(9L, 3L), album.tracks.map { it.id })
            }
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `large playlist preserves order and handles page errors off main without dropping the cache`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val main = Thread.currentThread()
        val errorThreads = mutableListOf<Thread>()
        val app = mock(Application::class.java)
        `when`(app.getString(CoreCommonR.string.error_api_code, 405)).thenAnswer {
            errorThreads += Thread.currentThread()
            "api code 405"
        }
        val ids = (3001L downTo 1L) - 7L + 7L
        val trackIds = ids.joinToString(",") { """{"id":$it}""" }
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"name":"Mix","tracks":[{"id":7,"name":"Existing"}],"trackIds":[$trackIds]}}"""
        )
        val pages = ids.filterNot { it == 7L }.chunked(300)
        for (page in pages) {
            val songs = page.reversed().joinToString(",") { """{"id":$it,"name":"Song $it"}""" }
            `when`(client.getSongDetailCancellable(page)).thenReturn("""{"code":200,"songs":[$songs]}""")
        }
        val vm = NeteaseCollectionDetailViewModel(app, client, cookieRepo, cacheRepo, playlistChanges)
        try {
            vm.startPlaylist(playlist(), forceRefresh = true)
            val loaded = vm.uiState.first { !it.loading }
            assertEquals(ids, loaded.tracks.map { it.id })
            assertEquals("Existing", loaded.tracks.last().name)
            assertEquals(10, pages.size)
            for (page in pages) verify(client).getSongDetailCancellable(page)

            `when`(client.getSongDetailCancellable(pages.last())).thenReturn("""{"code":405}""")
            vm.retry()
            val failed = vm.uiState.first { !it.loading }
            assertNotSame(main, errorThreads.single())
            assertEquals(PlaylistLoadFailure.Unknown, failed.error)
            assertEquals(listOf(7L), failed.tracks.map { it.id })
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `empty response preserves cache until an empty playlist is confirmed`() = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41}}""",
            """{"code":200,"playlist":{"id":41,"trackCount":0,"tracks":[]}}"""
        )
        val vm = viewModel()
        val scope = checkNotNull(vm.viewModelScope.coroutineContext[Job])
        val observers = scope.children.toSet()
        fun writes() = mockingDetails(cacheRepo).invocations.filter { it.method.name == "saveIfNewer" }
        vm.startPlaylist(playlist())
        withTimeout(5_000L) { scope.children.filterNot { it in observers }.toList().joinAll() }
        assertEquals(listOf(7L), vm.uiState.value.tracks.map { it.id })
        assertEquals(0, writes().size)
        vm.retry()
        withTimeout(5_000L) { scope.children.filterNot { it in observers }.toList().joinAll() }
        assertEquals(0, vm.uiState.value.tracks.size)
        assertEquals(0, writes().single().getArgument<CachedNeteasePlaylistDetail>(0).tracks.size)
    }

    @Test
    fun `an unchanged playlist accepts a new translation and a sparse refresh keeps it`() = runBlocking {
        val cache = cached().copy(recentTrackSignature = "v2:1#0:7|")
        `when`(cacheRepo.read(41L, null)).thenReturn(cache)
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"trackCount":1,"tracks":[{"id":7,"name":"Song","tns":["译名"]}]}}""",
            """{"code":200,"playlist":{"id":41,"trackCount":1,"tracks":[{"id":7,"name":"Updated"}]}}"""
        )
        val vm = viewModel()
        val scope = checkNotNull(vm.viewModelScope.coroutineContext[Job])
        val observers = scope.children.toSet()
        fun saved() = mockingDetails(cacheRepo).invocations.last { it.method.name == "saveIfNewer" }
            .getArgument<CachedNeteasePlaylistDetail>(0)
        vm.startPlaylist(playlist())
        withTimeout(5_000L) { scope.children.filterNot { it in observers }.toList().joinAll() }
        val refreshed = saved()
        assertEquals("Cached song", refreshed.tracks.single().name)
        assertEquals("译名", refreshed.tracks.single().subtitle)
        `when`(cacheRepo.read(41L, null)).thenReturn(refreshed)
        vm.retry()
        withTimeout(5_000L) { scope.children.filterNot { it in observers }.toList().joinAll() }
        assertEquals("Updated", saved().tracks.single().name)
        assertEquals("译名", saved().tracks.single().subtitle)
        assertEquals("译名", vm.uiState.value.tracks.single().subtitle)
    }

    @Test
    fun `a reused copy still learns whose liked songs it holds`() = runBlocking {
        `when`(cacheRepo.read(41L, null)).thenReturn(cached().copy(recentTrackSignature = "v2:1#0:7|"))
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"specialType":5,"creator":{"userId":9},"trackCount":1,"tracks":[{"id":7,"name":"Song"}]}}"""
        )
        suspend fun opened(offline: Boolean) = viewModel().run {
            startPlaylist(playlist(), offlineMode = offline)
            withTimeout(5_000L) { uiState.first { !it.loading } }
        }

        assertNull(opened(offline = true).header?.likedSongsOf)

        val confirmed = opened(offline = false)
        assertEquals("Cached song", confirmed.tracks.single().name)
        assertEquals(9L, confirmed.header?.likedSongsOf)
    }

    @Test
    fun `a partial refresh fills the gaps from the offline copy and saves the result`() = runBlocking {
        val old = cached().tracks.single()
        `when`(cacheRepo.read(41L, null)).thenReturn(cached().copy(
            tracks = listOf(old, old.copy(id = 8L), old.copy(id = 10L))
        ))
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"trackCount":3,
                "tracks":[{"id":9,"name":"First"}],"trackIds":[{"id":9},{"id":7},{"id":8}]}}"""
        )
        `when`(client.getSongDetailCancellable(listOf(7L, 8L))).thenReturn(
            """{"code":200,"songs":[{"id":8,"name":"New","tns":["译名"]}]}""",
            """{"code":200,"songs":[{"id":7,"name":"Recovered"},{"id":8,"name":"New","tns":["译名"]}]}"""
        )
        val vm = viewModel()
        val scope = checkNotNull(vm.viewModelScope.coroutineContext[Job])
        val observers = scope.children.toSet()
        fun writes() = mockingDetails(cacheRepo).invocations.filter { it.method.name == "saveIfNewer" }
        vm.startPlaylist(playlist())
        withTimeout(5_000L) { scope.children.filterNot { it in observers }.toList().joinAll() }
        val tracks = vm.uiState.value.tracks
        assertEquals(listOf("First", "Cached song", "New"), tracks.map { it.name })
        assertEquals("译名", tracks.last().subtitle)
        assertEquals(tracks.map { it.name }, writes().single().getArgument<CachedNeteasePlaylistDetail>(0).tracks.map { it.name })

        vm.retry()
        withTimeout(5_000L) { scope.children.filterNot { it in observers }.toList().joinAll() }
        val saved = writes().last().getArgument<CachedNeteasePlaylistDetail>(0)
        assertEquals(listOf("First", "Recovered", "New"), saved.tracks.map { it.name })
    }

    @Test
    fun `a playlist with songs the server no longer describes can be opened offline`() = runBlocking {
        `when`(cacheRepo.read(41L, null)).thenReturn(null)
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"trackCount":2,"tracks":[{"id":9,"name":"First"}],"trackIds":[{"id":9},{"id":7}]}}"""
        )
        `when`(client.getSongDetailCancellable(listOf(7L))).thenReturn("""{"code":200,"songs":[]}""")
        assertEquals(listOf("First"), savedAfterOpening())
    }

    @Test
    fun `a cut off list of ids never replaces a fuller offline copy`() = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"trackCount":3,"tracks":[{"id":9,"name":"First"}],"trackIds":[{"id":9}]}}"""
        )
        assertNull(savedAfterOpening())
    }

    @Test
    fun `a cut off list of ids does not replace what a sync saved while it was loading`() = runBlocking {
        val song = cached().tracks.single()
        `when`(cacheRepo.read(41L, null)).thenReturn(cached(), cached().copy(tracks = listOf(song, song.copy(id = 8L))))
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"trackCount":2,"tracks":[{"id":7,"name":"Song"}],"trackIds":[{"id":7}]}}"""
        )
        assertNull(savedAfterOpening())
    }

    @Test
    fun `a song the server lists twice is saved and shown once`() = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(
            """{"code":200,"playlist":{"id":41,"trackCount":2,"tracks":[{"id":7,"name":"Twice"}],"trackIds":[{"id":7},{"id":7}]}}"""
        )
        assertEquals(listOf("Twice"), savedAfterOpening())
    }

    @Test
    fun `an offline copy that holds a song twice opens with one row for it`() = runBlocking {
        val song = cached().tracks.single()
        `when`(cacheRepo.read(41L, null)).thenReturn(cached().copy(tracks = listOf(song, song, song.copy(id = 8L))))
        val vm = viewModel()
        vm.startPlaylist(playlist(), offlineMode = true)
        val shown = withTimeout(5_000L) { vm.uiState.first { !it.loading } }
        assertEquals(listOf(7L, 8L), shown.tracks.map { it.id })
    }

    private suspend fun savedAfterOpening(): List<String>? {
        val vm = viewModel()
        val scope = checkNotNull(vm.viewModelScope.coroutineContext[Job])
        val observers = scope.children.toSet()
        vm.startPlaylist(playlist())
        withTimeout(5_000L) { scope.children.filterNot { it in observers }.toList().joinAll() }
        return mockingDetails(cacheRepo).invocations.singleOrNull { it.method.name == "saveIfNewer" }
            ?.getArgument<CachedNeteasePlaylistDetail>(0)?.tracks?.map { it.name }
    }

    @Test
    fun `network failure retains cached tracks with a safe blocking error`() = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L)).thenAnswer { throw IOException("<html>private diagnostic</html>") }
        val vm = viewModel()

        vm.startPlaylist(playlist())
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertEquals(listOf(7L), state.tracks.map { it.id })
        assertEquals(PlaylistLoadFailure.Network, state.error)
    }

    @Test
    fun `parse failure retains cached tracks with a safe blocking error`() = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn("<html>private diagnostic</html>")
        val vm = viewModel()

        vm.startPlaylist(playlist())
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertEquals(listOf(7L), state.tracks.map { it.id })
        assertEquals(PlaylistLoadFailure.Unknown, state.error)
    }

    @Test
    fun `confirmed change reloads only the open destination and updates its tracks and count`(): Unit = runBlocking {
        val empty = """{"code":200,"playlist":{"id":41,"name":"Remote","trackCount":0,"tracks":[]}}"""
        val updated = """{"code":200,"playlist":{"id":41,"name":"Remote","trackCount":1,"tracks":[{"id":8,"name":"New"}],"trackIds":[{"id":8}]}}"""
        `when`(client.getPlaylistDetailCancellable(41L)).thenReturn(empty, updated)
        val vm = viewModel()
        val owner = Any()
        vm.startPlaylist(playlist(), owner = owner)
        withTimeout(5_000L) { vm.uiState.first { !it.loading } }
        playlistChanges.emit(42L)
        verify(client, times(1)).getPlaylistDetailCancellable(41L)

        playlistChanges.emit(41L)
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading && it.tracks.any { song -> song.id == 8L } } }
        assertEquals(1, state.header?.trackCount)
        vm.stop(owner)
        playlistChanges.emit(41L)
        verify(client, times(2)).getPlaylistDetailCancellable(41L)
    }

    @Test
    fun `explicit retry replaces the failed cache state with a successful response`() = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L))
            .thenAnswer { throw IOException("unavailable") }
            .thenReturn("""{"code":200,"playlist":{"id":41,"name":"Remote playlist","tracks":[]}}""")
        val vm = viewModel()
        vm.startPlaylist(playlist())
        withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        vm.retry()
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertNull(state.error)
        assertEquals("Remote playlist", state.header?.name)
    }

    @Test
    fun `explicit offline mode reads compatible cached tracks without a request`(): Unit = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L)).thenAnswer { throw IOException("should not request") }
        val vm = viewModel()

        vm.startPlaylist(playlist(), offlineMode = true)
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertNull(state.error)
        assertEquals(listOf(7L), state.tracks.map { it.id })
        verify(client, never()).getPlaylistDetailCancellable(41L)
    }

    @Test
    fun `offline playlist without cache reports a safe local error without a request`(): Unit = runBlocking {
        `when`(cacheRepo.read(41L, null)).thenReturn(null)
        `when`(client.getPlaylistDetailCancellable(41L)).thenAnswer { throw IOException("should not request") }
        val vm = viewModel()

        vm.startPlaylist(playlist(), offlineMode = true)
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertEquals(PlaylistLoadFailure.Offline, state.error)
        assertEquals(emptyList<SongItem>(), state.tracks)
        verify(client, never()).getPlaylistDetailCancellable(41L)
    }

    @Test
    fun `retry retains offline mode and cached content`(): Unit = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L)).thenAnswer { throw IOException("should not request") }
        val vm = viewModel()
        vm.startPlaylist(playlist(), offlineMode = true)
        withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        vm.retry()
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertNull(state.error)
        assertEquals(listOf(7L), state.tracks.map { it.id })
        verify(client, never()).getPlaylistDetailCancellable(41L)
    }

    @Test
    fun `explicit online retry resumes remote loading after offline entry`(): Unit = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L))
            .thenReturn("""{"code":200,"playlist":{"id":41,"name":"Remote playlist","tracks":[]}}""")
        val vm = viewModel()
        vm.startPlaylist(playlist(), offlineMode = true)
        val offline = withTimeout(5_000L) { vm.uiState.first { !it.loading } }
        assertEquals(listOf(7L), offline.tracks.map { it.id })

        vm.retry(offlineMode = false)
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertNull(state.error)
        assertEquals("Remote playlist", state.header?.name)
        verify(client, times(1)).getPlaylistDetailCancellable(41L)
    }

    @Test
    fun `offline album does not use the playlist cache or request remote content`(): Unit = runBlocking {
        `when`(client.getAlbumDetail(41L)).thenAnswer { throw IOException("should not request") }
        val vm = viewModel()

        vm.startAlbum(AlbumSummary(41L, "Album", "", 1), offlineMode = true)
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertEquals(PlaylistLoadFailure.Offline, state.error)
        verify(client, never()).getAlbumDetail(41L)
    }

    @Test
    fun `switching offline during detail loading cancels later track completion`(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>().also(gates::add)
        val release = CompletableDeferred<Unit>().also(gates::add)
        `when`(client.getPlaylistDetailCancellable(41L)).thenAnswer { invocation ->
            // rawArguments 保留 suspend 方法的 continuation，此方法固定返回 String
            @Suppress("UNCHECKED_CAST")
            val continuation = invocation.rawArguments.last() as Continuation<String>
            val response: suspend () -> String = {
                entered.complete(Unit)
                release.await()
                """{"code":200,"playlist":{"id":41,"name":"Remote playlist","tracks":[],"trackIds":[{"id":8}]}}"""
            }
            response.startCoroutineUninterceptedOrReturn(continuation)
        }
        `when`(client.getSongDetailCancellable(listOf(8L))).thenReturn("""{"code":200,"songs":[]}""")
        val vm = viewModel()
        val owner = Any()
        val initialJobs = vm.viewModelScope.coroutineContext[Job]?.children?.toSet().orEmpty()
        vm.startPlaylist(playlist(), owner = owner)
        withTimeout(5_000L) { entered.await() }
        val requestJobs = vm.viewModelScope.coroutineContext[Job]?.children?.filter { it !in initialJobs }?.toList().orEmpty()

        vm.updateOfflineMode(owner, true)
        release.complete(Unit)
        withTimeout(5_000L) { requestJobs.forEach { it.join() } }
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertNull(state.error)
        assertEquals(listOf(7L), state.tracks.map { it.id })
        verify(client, never()).getSongDetailCancellable(listOf(8L))
    }

    @Test
    fun `restoring online mode waits for explicit retry`(): Unit = runBlocking {
        `when`(client.getPlaylistDetailCancellable(41L))
            .thenReturn("""{"code":200,"playlist":{"id":41,"name":"Remote playlist","tracks":[]}}""")
        val vm = viewModel()
        val owner = Any()
        vm.startPlaylist(playlist(), offlineMode = true, owner = owner)
        withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        vm.updateOfflineMode(owner, false)
        verify(client, never()).getPlaylistDetailCancellable(41L)
        vm.retry(owner = owner)
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertNull(state.error)
        assertEquals("Remote playlist", state.header?.name)
        verify(client, times(1)).getPlaylistDetailCancellable(41L)
    }

    @Test
    fun `old owner cannot change or stop a new owner of the same playlist`(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>().also(gates::add)
        val release = CompletableDeferred<Unit>().also(gates::add)
        `when`(client.getPlaylistDetailCancellable(41L)).thenAnswer { invocation ->
            // rawArguments 保留 suspend 方法的 continuation，此方法固定返回 String
            @Suppress("UNCHECKED_CAST")
            val continuation = invocation.rawArguments.last() as Continuation<String>
            val response: suspend () -> String = {
                entered.complete(Unit)
                release.await()
                """{"code":200,"playlist":{"id":41,"name":"Remote playlist","tracks":[]}}"""
            }
            response.startCoroutineUninterceptedOrReturn(continuation)
        }
        val vm = viewModel()
        val oldOwner = Any()
        val newOwner = Any()
        vm.startPlaylist(playlist(), offlineMode = true, owner = oldOwner)
        withTimeout(5_000L) { vm.uiState.first { !it.loading } }
        vm.startPlaylist(playlist(), owner = newOwner)
        withTimeout(5_000L) { entered.await() }

        vm.updateOfflineMode(oldOwner, true)
        vm.stop(oldOwner)
        release.complete(Unit)
        val state = withTimeout(5_000L) { vm.uiState.first { !it.loading } }

        assertNull(state.error)
        assertEquals("Remote playlist", state.header?.name)
    }

    private fun viewModel() = NeteaseCollectionDetailViewModel(application, client, cookieRepo, cacheRepo, playlistChanges)
        .also(viewModels::add)

    private fun playlist() = PlaylistSummary(41L, "Playlist", "", 0L, 1)

    private fun cached() = CachedNeteasePlaylistDetail(
        playlistId = 41L,
        header = CachedNeteasePlaylistHeader(41L, "Cached playlist", "", 0L, 1),
        recentTrackSignature = "cached",
        tracks = listOf(CachedNeteasePlaylistTrack(7L, "Cached song", "Artist", "Album", 0L, 1000L, null, "7"))
    )
}
