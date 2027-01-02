package moe.ouom.neriplayer.ui.viewmodel.calibration

import java.util.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.spatial.fit.FitResult
import moe.ouom.neriplayer.core.player.spatial.fit.FitRound
import moe.ouom.neriplayer.core.player.spatial.fit.FitSound
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeadFitViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class Port : HeadFitPort {
        override val onHeadphones = MutableStateFlow(true)
        var sound: StateFlow<FitSound>? = null
        var playing = 0

        /** 放不出声音，或者被打断 */
        var broken = CompletableDeferred<Unit>()
        var full = false
        val kept = mutableListOf<Float>()
        override suspend fun play(sound: StateFlow<FitSound>) {
            this.sound = sound
            playing++
            try {
                broken.await()
            } finally {
                playing--
            }
        }
        override suspend fun keep(head: Float): Boolean = !full.also { if (!it) kept += head }
    }

    private val port = Port()

    private fun run(test: TestScope.(HeadFitViewModel) -> Unit) = runTest(dispatcher) {
        val viewModel = HeadFitViewModel(port, Random(7))
        runCurrent()
        test(viewModel)
    }

    private fun TestScope.begin(model: HeadFitViewModel) {
        model.start()
        runCurrent()
    }

    /** 拖到听着像 [size] 那么大，再照实说或者说反 */
    private fun TestScope.answer(model: HeadFitViewModel, size: Double, rightly: Boolean = true): FitRound {
        val round = checkNotNull(model.state.value.round)
        model.drag(((size - round.smallest) / (round.largest - round.smallest)).toFloat())
        runCurrent()
        assertEquals("what is heard follows the slider", FitSound.of(round, model.state.value.at), port.sound?.value)
        model.answer(left = round.onLeft == rightly)
        runCurrent()
        return round
    }

    @Test
    fun `four rounds end with the size that was heard`() = run { model ->
        begin(model)
        model.start()
        runCurrent()
        assertEquals(1, port.playing)
        val rounds = List(4) { answer(model, 1.1) }
        assertEquals(listOf(1, 2, 3, 4), rounds.map { it.number })
        assertEquals(HeadFitState(answers = rounds.map { it.onLeft }, result = FitResult.Fitted(1.1f)), model.state.value)
        assertEquals(listOf(1.1f), port.kept)
        assertEquals("the sound stops by itself", 0, port.playing)
    }

    /** 没拖就答，等于没听；每一次都从头拖起 */
    @Test
    fun `every round has to be dragged first`() = run { model ->
        begin(model)
        model.answer(left = true)
        assertEquals(1, model.state.value.round?.number)
        answer(model, 1.0)
        assertEquals(2 to 0f, model.state.value.round?.number to model.state.value.at)
        assertFalse(model.state.value.moved)
    }

    @Test
    fun `swapped sides and unsteady rounds change nothing`() = run { model ->
        begin(model)
        repeat(2) { answer(model, 1.0, rightly = false) }
        assertEquals(FitResult.Reversed, model.state.value.result)
        begin(model)
        for (size in listOf(0.4, 1.4, 0.5, 1.4)) answer(model, size)
        assertEquals(FitResult.Unsteady, model.state.value.result)
        assertTrue(port.kept.isEmpty())
        assertEquals(0, port.playing)
    }

    @Test
    fun `leaving stops the sound but keeps a finished result`() = run { model ->
        begin(model)
        answer(model, 1.0)
        model.cancel()
        runCurrent()
        assertEquals(HeadFitState() to 0, model.state.value to port.playing)
        // 已经停了，慢了半拍的手指不能又开始
        model.drag(0.5f)
        model.answer(left = true)
        assertEquals(HeadFitState(), model.state.value)
        begin(model)
        repeat(4) { answer(model, 1.0) }
        model.cancel()
        assertEquals(FitResult.Fitted(1f), model.state.value.result)
    }

    @Test
    fun `losing the sound or the storage is said`() = run { model ->
        begin(model)
        port.broken.complete(Unit)
        runCurrent()
        assertEquals(HeadFitState(problem = HeadFitProblem.STOPPED), model.state.value)
        port.broken = CompletableDeferred()
        port.full = true
        begin(model)
        repeat(4) { answer(model, 1.0) }
        assertEquals(HeadFitState(problem = HeadFitProblem.NOT_SAVED), model.state.value)
    }

    /** 拔了耳机会从扬声器出来；状态只跳一下的不算 */
    @Test
    fun `it needs headphones all the time`() = run { model ->
        begin(model)
        port.onHeadphones.value = false
        advanceTimeBy(300)
        port.onHeadphones.value = true
        advanceTimeBy(2_000)
        assertNotNull(model.state.value.round)
        port.onHeadphones.value = false
        advanceTimeBy(2_000)
        assertEquals(HeadFitState(problem = HeadFitProblem.STOPPED) to 0, model.state.value to port.playing)
        begin(model)
        assertEquals("nothing starts without them", HeadFitState(problem = HeadFitProblem.STOPPED), model.state.value)
    }
}
