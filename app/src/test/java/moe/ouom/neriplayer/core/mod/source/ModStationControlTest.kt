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
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModRadioPhase
import moe.ouom.neriplayer.mod.manifest.ModPermission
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
    private var allowed = true
    private var stops = 0
    private val station = mock(ModRadioStation::class.java, Answer { call ->
        when (call.method.name) {
            "getState" -> state
            "canStart" -> able
            "start" -> allowed.also { if (it) state.value = ModRadioState(call.arguments[0] as ModRadioMode, starting = true) }
            "stopOf" -> null.also { if (state.value.mode?.modId == call.arguments[0]) { stops++; state.value = ModRadioState() } }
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
        // 模组自己画的开关，用户从菜单里打开的也要关得掉
        state.value = ModRadioState(ModRadioMode("a.b"))
        assertEquals(ModRadioPhase.Playing, control.phase("a.b"))
        control.stop("a.b")
        assertEquals("the one the user started in the menu is the same radio", 2, stops)
    }

    /** 刚好在这时收回了权限，不能告诉脚本已经开始了 */
    @Test
    fun aRadioThatMayNotStartIsReported() {
        allowed = false
        val error = assertThrows(ModDeniedException::class.java) { runTest { control.start("a.b", null) } }
        assertEquals(ModPermission.PlayerControl, error.permission)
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
