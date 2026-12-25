package moe.ouom.neriplayer.ui.viewmodel.tab

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthHealth
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ExploreHighQualityLoadCoalescingTest {
    private val cookies = MutableStateFlow(mapOf("MUSIC_U" to "synthetic-account-a"))
    private val localOnly = MutableStateFlow(false)
    private val client = mock(NeteaseClient::class.java)
    private val startedRequests = LinkedBlockingQueue<PendingRequest>()
    private val ownedRequests = CopyOnWriteArrayList<PendingRequest>()
    private val cookieRepo = mock(NeteaseCookieRepository::class.java)
    private var viewModel: ExploreViewModel? = null

    @Before
    fun prepareDependencies() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        `when`(cookieRepo.cookieFlow).thenReturn(cookies)
        `when`(cookieRepo.authHealthFlow).thenReturn(MutableStateFlow(SavedCookieAuthHealth()))
        `when`(cookieRepo.getCookiesOnce()).thenAnswer { cookies.value }
        `when`(client.getHighQualityPlaylists(anyString(), anyInt(), anyLong())).thenAnswer { invocation ->
            val request = PendingRequest(invocation.getArgument(0))
            ownedRequests += request
            startedRequests.put(request)
            request.response()
        }
    }

    @After
    fun releaseOwnedResources() {
        viewModel?.viewModelScope?.cancel()
        ownedRequests.forEach { it.release.countDown() }
        runBlocking { viewModel?.viewModelScope?.coroutineContext?.get(Job)?.join() }
        Dispatchers.resetMain()
    }

    @Test
    fun `applying the mode preserves an active search and a manually selected source on return`() {
        val vm = createViewModel()
        vm.applyBrowseDefault(SearchSource.BILIBILI, "demo")
        assertEquals(SearchSource.NETEASE, vm.uiState.value.selectedSearchSource)
        vm.applyBrowseDefault(SearchSource.NETEASE, "")
        vm.applyBrowseDefault(SearchSource.BILIBILI, "")
        assertEquals(SearchSource.BILIBILI, vm.uiState.value.selectedSearchSource)
        vm.setSearchSource(SearchSource.NETEASE)
        vm.applyBrowseDefault(SearchSource.BILIBILI, "")
        assertEquals(SearchSource.NETEASE, vm.uiState.value.selectedSearchSource)
    }

    @Test
    fun `the selected source stays provisional until the first browse default is applied`() {
        val vm = createViewModel()
        assertFalse(vm.uiState.value.browseSourceSettled)
        val observed = CopyOnWriteArrayList<ExploreUiState>()
        vm.viewModelScope.launch { vm.uiState.collect { observed += it } }

        vm.applyBrowseDefault(SearchSource.BILIBILI, "")
        assertEquals(SearchSource.BILIBILI, vm.uiState.value.selectedSearchSource)
        assertTrue(vm.uiState.value.browseSourceSettled)
        assertTrue(
            "the provisional source must never be published as settled: $observed",
            observed.none { it.browseSourceSettled && it.selectedSearchSource != SearchSource.BILIBILI }
        )

        vm.setSearchSource(SearchSource.NETEASE)
        assertTrue("later source changes keep the settled flag", vm.uiState.value.browseSourceSettled)
    }

    @Test
    fun `an active search settles the source without switching it`() {
        val vm = createViewModel()
        vm.applyBrowseDefault(SearchSource.BILIBILI, "demo")
        assertEquals(SearchSource.NETEASE, vm.uiState.value.selectedSearchSource)
        assertTrue(vm.uiState.value.browseSourceSettled)
    }

    @Test
    fun `a login made while only local music is shown reloads once Explore is back`(): Unit = runBlocking {
        val vm = createViewModel()
        nextRequest().complete(101L)
        loadedState(vm, 101L)

        localOnly.value = true
        cookies.value = mapOf("MUSIC_U" to "next-account")
        assertNull("nothing may be requested while Explore is hidden", startedRequests.poll(300L, TimeUnit.MILLISECONDS))

        localOnly.value = false
        nextRequest().complete(202L)
        loadedState(vm, 202L)
    }

    @Test
    fun `hiding Explore stops the running request and showing it again starts over`(): Unit = runBlocking {
        val vm = createViewModel()
        val interrupted = nextRequest()
        val job = checkNotNull(vm.highQualityLoadJobForTest())

        localOnly.value = true
        withTimeout(5_000L) { vm.uiState.first { !it.loading } }
        assertTrue(job.isCancelled)
        interrupted.complete(101L)
        job.join()
        assertTrue(vm.uiState.value.playlists.isEmpty())
        assertTrue(startedRequests.isEmpty())

        localOnly.value = false
        nextRequest().complete(202L)
        loadedState(vm, 202L)
    }

    @Test
    fun `same category entry requests retain the running response without cancelling or restarting it`(): Unit = runBlocking {
        val vm = createViewModel()
        val original = nextRequest()
        val originalJob = checkNotNull(vm.highQualityLoadJobForTest())
        assertEquals("全部", original.category)

        vm.loadHighQuality()
        vm.loadHighQuality("tag_all")

        assertFalse("duplicate entry requests cancelled the running load", originalJob.isCancelled)
        original.complete(101L)
        val state = loadedState(vm, 101L)
        assertEquals("tag_all", state.selectedTag)
        assertNull(state.error)
        verify(client, times(1)).getHighQualityPlaylists("全部", 50, 0L)
        assertTrue(startedRequests.isEmpty())
    }

    @Test
    fun `changing category cancels the old load and only publishes the selected category`(): Unit = runBlocking {
        val vm = createViewModel()
        val original = nextRequest()
        val originalJob = checkNotNull(vm.highQualityLoadJobForTest())

        vm.loadHighQuality("tag_pop")
        val replacement = nextRequest()
        assertEquals("流行", replacement.category)
        assertTrue(originalJob.isCancelled)
        replacement.complete(202L)
        assertEquals("tag_pop", loadedState(vm, 202L).selectedTag)

        original.complete(101L)
        originalJob.join()
        assertEquals(listOf(202L), vm.uiState.value.playlists.map { it.id })
        verify(client, times(1)).getHighQualityPlaylists("全部", 50, 0L)
        verify(client, times(1)).getHighQualityPlaylists("流行", 50, 0L)
    }

    @Test
    fun `cookie change reloads the same category and rejects the previous account response`(): Unit = runBlocking {
        val vm = createViewModel()
        val previousAccount = nextRequest()
        val previousJob = checkNotNull(vm.highQualityLoadJobForTest())

        cookies.value = mapOf("MUSIC_U" to "synthetic-account-b")
        val currentAccount = nextRequest()
        assertEquals("全部", currentAccount.category)
        assertTrue(previousJob.isCancelled)
        currentAccount.complete(303L)
        loadedState(vm, 303L)

        previousAccount.complete(101L)
        previousJob.join()
        assertEquals(listOf(303L), vm.uiState.value.playlists.map { it.id })
        verify(client, times(2)).getHighQualityPlaylists("全部", 50, 0L)
    }

    @Test
    fun `completed category can still be explicitly reloaded`(): Unit = runBlocking {
        val vm = createViewModel()
        nextRequest().complete(101L)
        loadedState(vm, 101L)

        vm.loadHighQuality()
        nextRequest().complete(404L)

        assertEquals("tag_all", loadedState(vm, 404L).selectedTag)
        verify(client, times(2)).getHighQualityPlaylists("全部", 50, 0L)
    }

    @Test
    fun `failed category can retry and publish a successful response`(): Unit = runBlocking {
        val vm = createViewModel()
        nextRequest().fail(IOException("synthetic network failure"))
        val failed = withTimeout(5_000L) { vm.uiState.first { !it.loading && it.error != null } }
        assertTrue(failed.playlists.isEmpty())

        vm.loadHighQuality()
        nextRequest().complete(505L)

        assertNull(loadedState(vm, 505L).error)
        verify(client, times(2)).getHighQualityPlaylists("全部", 50, 0L)
    }

    private fun createViewModel(): ExploreViewModel = ExploreViewModel(
        application = ApplicationProvider.getApplicationContext(),
        neteaseCookieRepository = { cookieRepo },
        youtubeEnabledFlow = { MutableStateFlow(false) },
        highQualityClient = { client },
        localOnlyModeFlow = { localOnly }
    ).also {
        viewModel = it
        it.loadHighQuality()
    }

    private fun nextRequest(): PendingRequest {
        val request = startedRequests.poll(5L, TimeUnit.SECONDS)
        assertNotNull("expected the real ViewModel request to reach the client", request)
        return checkNotNull(request)
    }

    private suspend fun loadedState(vm: ExploreViewModel, id: Long): ExploreUiState = withTimeout(5_000L) {
        vm.uiState.first { !it.loading && it.playlists.map { playlist -> playlist.id } == listOf(id) }
    }

    private class PendingRequest(val category: String) {
        val release = CountDownLatch(1)
        private var playlistId = 0L
        private var failure: IOException? = null

        fun complete(id: Long) {
            playlistId = id
            release.countDown()
        }

        fun fail(error: IOException) {
            failure = error
            release.countDown()
        }

        fun response(): String {
            check(release.await(10L, TimeUnit.SECONDS)) { "test did not release its owned request" }
            failure?.let { throw it }
            return """{"code":200,"playlists":[{"id":$playlistId,"name":"Fixture $playlistId"}]}"""
        }
    }
}
