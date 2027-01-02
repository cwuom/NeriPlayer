package moe.ouom.neriplayer.ui.viewmodel.calibration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProblem
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneResult
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.ui.screen.calibration.sampleHeadphones
import moe.ouom.neriplayer.ui.screen.calibration.sampleProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeadphoneCalibrationViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class Port : HeadphoneCalibrationPort {
        override val headphones = MutableStateFlow<HeadphoneStatus?>(sampleHeadphones())
        override val progress = MutableStateFlow(CalibrationProgress())
        override val position = MutableStateFlow(0f)
        var answer = CompletableDeferred<HeadphoneResult>()
        val done = mutableListOf<String>()
        override suspend fun calibrate(headphones: String): HeadphoneResult {
            done += "calibrate $headphones"
            return answer.await()
        }
        override fun skip(headphones: String) { done += "skip $headphones" }
        override fun compare(uncorrected: Boolean) { done += "compare $uncorrected" }
    }

    private val port = Port()

    private fun run(test: TestScope.(HeadphoneCalibrationViewModel) -> Unit) = runTest(dispatcher) {
        val viewModel = HeadphoneCalibrationViewModel(port)
        runCurrent()
        port.done.clear()
        test(viewModel)
    }

    @Test
    fun `a measurement ends with the curve`() = run { model ->
        model.start()
        model.start()
        runCurrent()
        assertEquals(CalibrationPhase.MEASURING, model.state.value.phase)
        assertEquals(1, port.done.count { it == "calibrate OPPO Enco X3" })
        port.answer.complete(HeadphoneResult.Done(sampleProfile()))
        runCurrent()
        assertEquals(CalibrationPhase.DONE, model.state.value.phase)
        assertNotNull(model.state.value.effect)
        model.compare(uncorrected = true)
        assertTrue(model.state.value.comparing)
        model.again()
        assertEquals(HeadphoneCalibrationState(), model.state.value)
        assertEquals("compare false", port.done.last())
    }

    @Test
    fun `a failed measurement says why and can be repeated`() = run { model ->
        model.start()
        port.answer.complete(HeadphoneResult.Failed(CalibrationProblem.MOVED))
        runCurrent()
        assertEquals(HeadphoneCalibrationState(problem = CalibrationProblem.MOVED), model.state.value)
        port.answer = CompletableDeferred()
        model.start()
        assertNull(model.state.value.problem)
        model.cancel()
        runCurrent()
        assertEquals(HeadphoneCalibrationState(), model.state.value)
        model.refuse()
        assertEquals(CalibrationProblem.NO_MICROPHONE, model.state.value.problem)
    }

    @Test
    fun `losing the headphones stops the measurement`() = run { model ->
        model.start()
        runCurrent()
        // 偶尔跳一下不算
        port.headphones.value = null
        advanceTimeBy(300)
        port.headphones.value = sampleHeadphones()
        advanceTimeBy(2_000)
        assertEquals(CalibrationPhase.MEASURING, model.state.value.phase)
        port.headphones.value = null
        advanceTimeBy(1_000)
        assertEquals(HeadphoneCalibrationState(problem = CalibrationProblem.INTERRUPTED), model.state.value)
        model.start()
        assertEquals(CalibrationProblem.INTERRUPTED, model.state.value.problem)
        assertEquals(1, port.done.count { it.startsWith("calibrate") })
    }

    @Test
    fun `cancelling leaves everything but a running measurement alone`() = run { model ->
        model.refuse()
        model.cancel()
        assertEquals("nothing was measured yet", CalibrationProblem.NO_MICROPHONE, model.state.value.problem)
        model.start()
        port.answer.complete(HeadphoneResult.Done(sampleProfile()))
        runCurrent()
        model.cancel()
        assertEquals("the result stays", CalibrationPhase.DONE, model.state.value.phase)
    }

    @Test
    fun `changing headphones does not interrupt the screen while measuring`() = run { model ->
        model.start()
        runCurrent()
        port.headphones.value = HeadphoneStatus("AirPods", sampleProfile("AirPods"), skipped = false)
        runCurrent()
        assertEquals(CalibrationPhase.MEASURING, model.state.value.phase)
    }

    @Test
    fun `calibrated headphones show their last result`() = run { model ->
        assertEquals(CalibrationPhase.READY, model.state.value.phase)
        port.headphones.value = HeadphoneStatus("AirPods", sampleProfile("AirPods"), skipped = false)
        runCurrent()
        assertEquals(CalibrationPhase.DONE, model.state.value.phase)
        model.skip()
        port.headphones.value = sampleHeadphones()
        runCurrent()
        assertEquals(CalibrationPhase.READY, model.state.value.phase)
        model.skip()
        assertEquals(listOf("skip OPPO Enco X3"), port.done.filter { it.startsWith("skip") })
    }
}
