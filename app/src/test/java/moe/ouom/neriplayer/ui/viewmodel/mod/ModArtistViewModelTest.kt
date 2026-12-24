package moe.ouom.neriplayer.ui.viewmodel.mod

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModArtistPage
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.manifest.ModListKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModArtistViewModelTest {
    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun theNameIsThereBeforeTheRestAndAfterAFailure() {
        val artist = ModArtist("a.b", "1", "Neri")
        val page = ModArtistPage(artist, description = "Bio", tabs = listOf(ModListKind("songs", type = "songs")))
        var offline = true
        val vm = ModArtistViewModel(artist, mock(ModCatalog::class.java, Answer { if (offline) throw IOException("offline") else page }))
        assertEquals("Neri", vm.state.value.page.artist.name)
        assertTrue(vm.state.value.error != null && !vm.state.value.loading)
        offline = false
        vm.load()
        assertEquals(page, vm.state.value.page)
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.loading)
        vm.show("1/me")
        assertEquals(page, vm.state.value.page)
        assertEquals(page, vm.shownTo("1/me", vm.state.value).page)
        assertEquals("not even for one frame", ModArtistPage(artist), vm.shownTo("1/you", vm.state.value).page)
        offline = true
        vm.show("1/you")
        assertEquals("what another account saw is gone", ModArtistPage(artist), vm.state.value.page)
        assertTrue(vm.state.value.error != null)
    }
}
