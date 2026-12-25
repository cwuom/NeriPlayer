package moe.ouom.neriplayer.ui.viewmodel.server

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbumDiscovery
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerExploreViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val first = SubsonicProfile("00000000-0000-0000-0000-000000000001", "One", "https://one.test/", "user")
    private val second = first.copy(id = "00000000-0000-0000-0000-000000000002", label = "Two")
    private val profiles = MutableStateFlow(listOf(first, second))
    private data class Request(val key: ServerBrowseKey, val force: Boolean, val result: Continuation<ServerBrowsePage>)
    private val requests = mutableListOf<Request>()
    private lateinit var vm: ServerExploreViewModel
    private lateinit var repository: SubsonicRepository
    private var accountsFail = false

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(profiles)
        runBlocking { doAnswer { if (accountsFail) throw IllegalStateException("unavailable") }.`when`(accounts).load() }
        repository = mock(SubsonicRepository::class.java) { call ->
            when (call.method.name) {
                "getAccounts" -> accounts
                "browse" -> {
                    @Suppress("UNCHECKED_CAST")
                    val result = call.rawArguments.last() as Continuation<ServerBrowsePage>
                    requests += Request(call.arguments[0] as ServerBrowseKey, call.arguments[1] as Boolean, result)
                    COROUTINE_SUSPENDED
                }
                else -> null
            }
        }
        vm = ServerExploreViewModel(repository)
    }

    @After fun tearDown() { vm.viewModelScope.cancel(); Dispatchers.resetMain() }

    private fun song(profile: SubsonicProfile, id: String): SongItem {
        val ref = ServerSongRef(profile.id, id)
        return SongItem(ref.numericId, id, "Artist", "Album", 0, 180_000, null,
            channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)
    }

    @Test fun `only active enabled servers search after the debounce`() = runTest(dispatcher) {
        profiles.value = listOf(first, second.copy(enabled = false))
        runCurrent()
        assertTrue(requests.isEmpty())
        vm.setContext(" Artist ", true)
        runCurrent()
        assertTrue(requests.isEmpty())
        advanceTimeBy(300); runCurrent()
        assertEquals(first.id, requests.single().key.profileId)
        assertEquals("Artist", requests.single().key.value)
        assertEquals("search", requests.single().key.kind)
        requests.single().result.resume(ServerBrowsePage())
        runCurrent()
        assertFalse(vm.state.value.sections.single().loading)
    }

    @Test fun `fast server publishes before slow server fails and equal ids stay isolated`() = runTest(dispatcher) {
        vm.setContext("same", true); advanceTimeBy(300); runCurrent()
        requests[1].result.resume(ServerBrowsePage(songs = listOf(song(second, "same"))))
        runCurrent()
        assertTrue(vm.state.value.sections[0].loading)
        assertEquals(second.id, ServerSongRef.from(vm.state.value.sections[1].page.songs.single())?.profileId)
        requests[0].result.resumeWithException(java.io.IOException("slow server"))
        runCurrent()
        assertNotNull(vm.state.value.sections[0].error)
        assertNull(vm.state.value.sections[1].error)
        vm.retry(first.id); runCurrent()
        requests.last().result.resume(ServerBrowsePage(songs = listOf(song(first, "same"))))
        runCurrent()
        val all = vm.state.value.sections.flatMap { it.page.songs }
        assertEquals(2, all.size)
        assertNotEquals(all[0].audioId, all[1].audioId)
    }

    @Test fun `retry loads the accounts again after they failed and the servers otherwise`() = runTest(dispatcher) {
        accountsFail = true
        vm.viewModelScope.cancel()
        vm = ServerExploreViewModel(repository)
        vm.setContext("", true); runCurrent()
        assertEquals(CoreCommonR.string.server_error_load_accounts, vm.state.value.accountsError)
        assertTrue(vm.state.value.sections.isEmpty())
        vm.retry(); runCurrent()
        assertNotNull(vm.state.value.accountsError)
        assertTrue(requests.isEmpty())

        accountsFail = false
        vm.retry(); runCurrent()
        assertNull(vm.state.value.accountsError)
        assertFalse(vm.state.value.accountsLoading)
        assertEquals(listOf(first.id, second.id), requests.map { it.key.profileId })

        requests[0].result.resumeWithException(java.io.IOException()); requests[1].result.resume(ServerBrowsePage())
        runCurrent()
        assertNotNull(vm.state.value.sections[0].error)
        vm.retry(); runCurrent()
        assertEquals(4, requests.size)
        assertTrue(requests.drop(2).all { it.force })
    }

    @Test fun `pagination failure retries the same server offset and deduplicates only within it`() = runTest(dispatcher) {
        profiles.value = listOf(first)
        vm.setContext("track", true); advanceTimeBy(300); runCurrent()
        val one = song(first, "one"); val two = song(first, "two")
        requests[0].result.resume(ServerBrowsePage(songs = listOf(one, two), hasMore = true))
        runCurrent()
        vm.loadMore(first.id); runCurrent()
        assertEquals(2, requests.last().key.offset)
        requests.last().result.resumeWithException(java.io.IOException())
        runCurrent()
        assertEquals(listOf(one, two), vm.state.value.sections.single().page.songs)
        vm.retry(first.id); runCurrent()
        assertEquals(2, requests.last().key.offset)
        assertTrue(requests.last().force)
        requests.last().result.resume(ServerBrowsePage(songs = listOf(two, song(first, "three"))))
        runCurrent()
        assertEquals(3, vm.state.value.sections.single().page.songs.size)
        assertEquals(4, vm.state.value.sections.single().nextOffset)
        assertFalse(vm.state.value.sections.single().page.hasMore)
    }

    @Test fun `a next page that repeats loaded rows ends paging and marks the section states`() = runTest(dispatcher) {
        profiles.value = listOf(first)
        vm.setContext("track", true); advanceTimeBy(300); runCurrent()
        val section = { vm.state.value.sections.single() }
        assertTrue(section().loading)
        assertFalse(section().refreshing)
        assertFalse(section().loadingMore)
        val one = song(first, "one"); val two = song(first, "two")
        requests[0].result.resume(ServerBrowsePage(songs = listOf(one, two), hasMore = true))
        runCurrent()
        assertTrue(section().hasContent)
        vm.loadMore(first.id); runCurrent()
        assertTrue(section().loadingMore)
        assertFalse(section().refreshing)
        // 忽略 offset 的服务器会一直返回同一页
        requests.last().result.resume(ServerBrowsePage(songs = listOf(one, two), hasMore = true))
        runCurrent()
        assertEquals(listOf(one, two), section().page.songs)
        assertFalse(section().page.hasMore)
        val count = requests.size
        vm.loadMore(first.id); runCurrent()
        assertEquals(count, requests.size)
        vm.refresh(first.id); runCurrent()
        assertTrue(section().refreshing)
        assertFalse(section().loadingMore)
        requests.last().result.resume(ServerBrowsePage())
        runCurrent()
        assertTrue(section().isEmptyResult)
    }

    @Test fun `late response after query change cannot overwrite the new search`() = runTest(dispatcher) {
        profiles.value = listOf(first)
        vm.setContext("old", true); advanceTimeBy(300); runCurrent()
        val old = requests.single()
        vm.setContext("new", true); advanceTimeBy(300); runCurrent()
        requests.last().result.resume(ServerBrowsePage(songs = listOf(song(first, "new"))))
        runCurrent()
        old.result.resume(ServerBrowsePage(songs = listOf(song(first, "old"))))
        runCurrent()
        assertEquals("new", vm.state.value.sections.single().page.songs.single().name)
        assertEquals("new", vm.state.value.query)
    }

    @Test fun `server refresh starts at zero after failed pagination without refreshing other servers`() = runTest(dispatcher) {
        vm.setContext("track", true); advanceTimeBy(300); runCurrent()
        requests.toList().forEach { request ->
            val profile = if (request.key.profileId == first.id) first else second
            request.result.resume(ServerBrowsePage(songs = listOf(song(profile, "saved")), hasMore = true))
        }
        runCurrent()
        vm.loadMore(first.id); runCurrent()
        requests.last().result.resumeWithException(java.io.IOException()); runCurrent()
        val count = requests.size
        vm.refresh(first.id); runCurrent()
        assertEquals(count + 1, requests.size)
        assertEquals(first.id, requests.last().key.profileId)
        assertEquals(0, requests.last().key.offset)
        assertTrue(requests.last().force)
        requests.last().result.resume(ServerBrowsePage()); runCurrent()
        assertTrue(vm.state.value.sections.first().page.songs.isEmpty())
        assertEquals("saved", vm.state.value.sections.last().page.songs.single().name)
    }

    @Test fun `account revision and removal invalidate old results`() = runTest(dispatcher) {
        vm.setContext("", true); runCurrent()
        val old = requests.toList()
        profiles.value = listOf(first.copy(revision = 2))
        runCurrent()
        assertEquals(2L, requests.last().key.revision)
        requests.last().result.resume(ServerBrowsePage())
        runCurrent()
        old.forEach { it.result.resume(ServerBrowsePage(songs = listOf(song(second, "obsolete")))) }
        runCurrent()
        assertEquals(1, vm.state.value.sections.size)
        assertTrue(vm.state.value.sections.single().page.songs.isEmpty())
        assertEquals(2L, vm.state.value.sections.single().profile.revision)
    }

    @Test fun `server filter reuses loaded results and category search supports albums and artists`() = runTest(dispatcher) {
        vm.setContext("artist", true); advanceTimeBy(300); runCurrent()
        requests.toList().forEach { it.result.resume(ServerBrowsePage()) }; runCurrent()
        vm.selectProfile(second.id); runCurrent()
        assertEquals(2, requests.size)
        vm.setCategory(ServerLibraryCategory.ALBUMS); runCurrent()
        assertEquals(second.id, requests.last().key.profileId)
        assertEquals("search-albums", requests.last().key.kind)
        assertEquals("artist", requests.last().key.value)
        requests.last().result.resume(ServerBrowsePage()); runCurrent()
        vm.setCategory(ServerLibraryCategory.ARTISTS); runCurrent()
        assertEquals("search-artists", requests.last().key.kind)
        assertEquals("artist", requests.last().key.value)
        requests.last().result.resume(ServerBrowsePage(
            artists = listOf(ServerArtist(second.id, "art-1", "Artist One", null, 3)),
            hasMore = true
        )); runCurrent()
        assertEquals(1, vm.state.value.sections.last().nextOffset)
        vm.loadMore(second.id); runCurrent()
        assertEquals(1, requests.last().key.offset)
        requests.last().result.resume(ServerBrowsePage(
            artists = listOf(
                ServerArtist(second.id, "art-1", "Artist One", null, 3),
                ServerArtist(second.id, "art-2", "Artist Two", null, 1)
            ),
            hasMore = false
        )); runCurrent()
        assertEquals(listOf("art-1", "art-2"), vm.state.value.sections.last().page.artists.map { it.id })
        assertEquals(3, vm.state.value.sections.last().nextOffset)
        vm.setContext("", true); runCurrent()
        assertEquals("discover-newest", requests.last().key.kind)
        requests.last().result.resume(ServerBrowsePage()); runCurrent()
        vm.setDiscovery(ServerAlbumDiscovery.RANDOM); runCurrent()
        assertEquals("discover-random", requests.last().key.kind)
        requests.last().result.resume(ServerBrowsePage()); runCurrent()
    }

    @Test fun `failed refresh retains usable songs and leaving cancels publication`() = runTest(dispatcher) {
        profiles.value = listOf(first)
        vm.setContext("track", true); advanceTimeBy(300); runCurrent()
        val saved = song(first, "saved")
        requests.single().result.resume(ServerBrowsePage(songs = listOf(saved))); runCurrent()
        vm.refresh(); runCurrent()
        assertTrue(requests.last().force)
        requests.last().result.resumeWithException(java.io.IOException()); runCurrent()
        assertEquals(listOf(saved), vm.state.value.sections.single().page.songs)
        vm.refresh(); runCurrent()
        vm.setContext("track", false)
        requests.last().result.resume(ServerBrowsePage(songs = listOf(song(first, "late")))); runCurrent()
        assertEquals(listOf(saved), vm.state.value.sections.single().page.songs)
        assertFalse(vm.state.value.sections.single().loading)
    }

    @Test fun `profile update with active query debounces instead of querying immediately`() = runTest(dispatcher) {
        profiles.value = emptyList()
        vm.setContext("jazz", true); advanceTimeBy(300); runCurrent()
        assertTrue(requests.isEmpty())

        profiles.value = listOf(first)
        runCurrent()
        assertTrue(requests.isEmpty())

        advanceTimeBy(300); runCurrent()
        assertEquals(1, requests.size)
        assertEquals("jazz", requests.single().key.value)
        requests.single().result.resume(ServerBrowsePage()); runCurrent()

        vm.setContext("", true); runCurrent()
        assertEquals(2, requests.size)
        requests.last().result.resume(ServerBrowsePage()); runCurrent()

        profiles.value = listOf(first, second)
        runCurrent()
        assertEquals(4, requests.size)
    }
}
