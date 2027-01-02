package moe.ouom.neriplayer.ui.viewmodel.server

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerPlaylistsViewModelTest {
    private class Request(val profileId: String, val category: ServerLibraryCategory, val force: Boolean, val result: Continuation<ServerBrowsePage>)

    private val dispatcher = StandardTestDispatcher()
    private val home = SubsonicProfile("home", "Home", "https://home.test/", "user")
    private val work = SubsonicProfile("work", "Work", "https://work.test/", "user")
    private val profiles = MutableStateFlow(listOf(home, work))
    private val saved = mutableMapOf<String, ServerBrowsePage>()
    private val requests = mutableListOf<Request>()
    private lateinit var vm: ServerPlaylistsViewModel

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        val accounts = mock(SubsonicAccounts::class.java)
        `when`(accounts.profiles).thenReturn(profiles)
        val repository = mock(SubsonicRepository::class.java) { call ->
            when (call.method.name) {
                "getAccounts" -> accounts
                "catalogKey" -> ServerBrowseKey(call.arguments[0] as String, 1L, "catalog-playlists")
                "cached" -> saved[(call.arguments[0] as ServerBrowseKey).profileId]
                "catalog" -> {
                    @Suppress("UNCHECKED_CAST")
                    val result = call.rawArguments.last() as Continuation<ServerBrowsePage>
                    requests += Request(call.arguments[0] as String, call.arguments[1] as ServerLibraryCategory, call.arguments[2] as Boolean, result)
                    COROUTINE_SUSPENDED
                }
                else -> null
            }
        }
        vm = ServerPlaylistsViewModel(repository)
    }

    @After fun tearDown() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun page(profile: SubsonicProfile, vararg names: String) = ServerBrowsePage(
        albums = names.map { ServerAlbum(profile.id, it, it, "user", null, 3, ServerCollectionKind.PLAYLIST) }
    )

    private fun names(profile: SubsonicProfile) = section(profile).playlists.map { it.name }

    private fun section(profile: SubsonicProfile) = vm.sections.value.single { it.profile.id == profile.id }

    @Test fun `every enabled server is asked for its playlists once the page is shown`() = runTest(dispatcher) {
        profiles.value = listOf(home, work.copy(enabled = false))
        runCurrent()
        assertTrue("nothing is asked before the page is on screen", requests.isEmpty())

        vm.show(offlineMode = false)
        runCurrent()
        assertEquals(home.id to ServerLibraryCategory.PLAYLISTS, requests.single().run { profileId to category })
        assertTrue(section(home).loading)
        requests.single().result.resume(page(home, "Morning", "Road trip"))
        runCurrent()
        assertEquals(listOf("Morning", "Road trip"), names(home))
        assertFalse(section(home).loading)
    }

    @Test fun `saved playlists are there before the server answers and stay when it does not`() = runTest(dispatcher) {
        saved[home.id] = page(home, "Saved")
        vm.show(offlineMode = false)
        runCurrent()
        assertEquals(listOf("Saved"), names(home))
        requests.first { it.profileId == home.id }.result.resumeWithException(IOException("down"))
        requests.first { it.profileId == work.id }.result.resume(page(work, "Focus"))
        runCurrent()
        assertEquals(listOf("Saved"), names(home))
        assertNotNull(section(home).error)
        assertEquals("one broken server does not hold up the other", listOf("Focus"), names(work))
        assertNull(section(work).error)
    }

    @Test fun `retry asks only the servers that failed`() = runTest(dispatcher) {
        vm.show(offlineMode = false)
        runCurrent()
        requests[0].result.resumeWithException(IOException("down"))
        requests[1].result.resume(page(work, "Focus"))
        runCurrent()
        requests.clear()

        vm.retry()
        runCurrent()
        assertEquals(home.id to true, requests.single().run { profileId to force })
        assertNull("the old failure is not shown while asking again", section(home).error)
        requests.single().result.resume(page(home, "Morning"))
        runCurrent()
        assertEquals(listOf("Morning"), names(home))

        vm.retry()
        runCurrent()
        assertEquals("with nothing broken everything is read again", listOf(home.id, work.id), requests.drop(1).map { it.profileId })
    }

    @Test fun `without a connection only saved playlists are shown`() = runTest(dispatcher) {
        saved[home.id] = page(home, "Saved")
        vm.show(offlineMode = true)
        runCurrent()
        assertTrue(requests.isEmpty())
        assertEquals(listOf("Saved"), names(home))
        assertTrue(vm.sections.value.none { it.loading || it.error != null })

        vm.show(offlineMode = false)
        runCurrent()
        assertEquals("back online the servers are asked", listOf(home.id, work.id), requests.map { it.profileId })
    }

    @Test fun `playlists follow the accounts while the page is open`() = runTest(dispatcher) {
        profiles.value = listOf(home)
        vm.show(offlineMode = false)
        runCurrent()
        requests.single().result.resume(page(home, "Morning"))
        runCurrent()

        profiles.value = listOf(home, work)
        runCurrent()
        assertEquals("a server that was already read is left alone", listOf(home.id, work.id), requests.map { it.profileId })
        assertEquals(listOf("Morning"), names(home))

        profiles.value = listOf(work)
        runCurrent()
        assertEquals(listOf(work.id), vm.sections.value.map { it.profile.id })

        val moved = work.copy(revision = work.revision + 1)
        profiles.value = listOf(moved)
        runCurrent()
        requests[1].result.resume(page(work, "Old address"))
        requests[2].result.resume(page(moved, "New address"))
        runCurrent()
        assertEquals("an answer from before the change is dropped", listOf("New address"), names(work))
    }
}
