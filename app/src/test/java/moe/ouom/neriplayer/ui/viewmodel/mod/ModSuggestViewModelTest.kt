package moe.ouom.neriplayer.ui.viewmodel.mod

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.mod.audio.ModCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModSuggestViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val asked = mutableListOf<String>()
    private var offline = false
    private val catalog = mock(ModCatalog::class.java, Answer { call ->
        if (call.method.name != "suggest") return@Answer RETURNS_DEFAULTS.answer(call)
        if (offline) throw IOException("offline")
        asked += "${call.arguments[0]}:${call.arguments[1]}"
        listOf("${call.arguments[1]}!")
    })
    private val vm by lazy { ModSuggestViewModel(catalog) }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun onlyTheLastWordTypedIsAsked() = runTest(dispatcher) {
        vm.show("a.b", "n")
        advanceTimeBy(100)
        vm.show("a.b", " ne ")
        advanceUntilIdle()
        assertEquals(listOf("a.b:ne"), asked)
        assertEquals(ModSuggestions("a.b", "ne", listOf("ne!")), vm.state.value)
    }

    @Test
    fun hotWordsAreAskedOncePerSource() = runTest(dispatcher) {
        vm.show("a.b", "")
        advanceUntilIdle()
        vm.show("c.d", "")
        advanceUntilIdle()
        vm.show("a.b", "")
        advanceUntilIdle()
        assertEquals(listOf("a.b:", "c.d:"), asked)
        assertEquals("a.b", vm.state.value.modId)
        vm.show(null, "")
        assertEquals(ModSuggestions(), vm.state.value)
    }

    @Test
    fun aFailureIsQuietAndTriedAgain() = runTest(dispatcher) {
        offline = true
        vm.show("a.b", "")
        advanceUntilIdle()
        assertEquals(emptyList<String>(), vm.state.value.words)
        offline = false
        vm.show("a.b", "")
        advanceUntilIdle()
        assertEquals(listOf("!"), vm.state.value.words)
    }
}
