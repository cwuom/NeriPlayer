package moe.ouom.neriplayer.core.mod.source

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModRadioPhase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModStationControlTest {
    private val state = MutableStateFlow(ModRadioState())
    private var able = true
    private var stops = 0
    private val station = mock(ModRadioStation::class.java, Answer { call ->
        when (call.method.name) {
            "getState" -> state
            "canStart" -> able
            "start" -> null.also { state.value = ModRadioState(call.arguments[0] as ModRadioMode, starting = true) }
            "stop" -> null.also { stops++; state.value = ModRadioState() }
            else -> null
        }
    })
    private val control = ModStationControl { station }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun aModOnlySeesAndEndsItsOwnRadio() = runTest {
        val seed = SongItem(1, "seed", "", "", 0, 0, null)
        control.start("a.b", seed)
        assertEquals(ModRadioMode("a.b", seed, byScript = true), state.value.mode)
        assertEquals(listOf(ModRadioPhase.Starting, ModRadioPhase.Off), listOf(control.phase("a.b"), control.phase("c.d")))
        state.value = state.value.copy(starting = false)
        assertEquals(ModRadioPhase.Playing, control.phase("a.b"))
        control.stop("c.d")
        assertEquals("the radio of another mod goes on", 0, stops)
        control.stop("a.b")
        assertEquals(1, stops)
    }

    @Test
    fun aSourceThatCannotChooseSongsSaysSo() {
        able = false
        val errors = listOf(null, SongItem(1, "seed", "", "", 0, 0, null)).map { song ->
            assertThrows(IOException::class.java) { runTest { control.start("a.b", song) } }.message.orEmpty()
        }
        assertEquals(listOf(false, true), errors.map { "similar()" in it })
        assertEquals(null, state.value.mode)
    }
}
