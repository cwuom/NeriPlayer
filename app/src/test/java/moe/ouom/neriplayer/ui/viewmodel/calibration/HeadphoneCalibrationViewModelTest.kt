package moe.ouom.neriplayer.ui.viewmodel.calibration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProblem
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneResult
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.calibration.PhoneEdge
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningAnswer
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningPair
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningSound
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile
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
        override val saved = MutableStateFlow(emptyList<HeadphoneProfile>())
        override val progress = MutableStateFlow(CalibrationProgress())
        override val position = MutableStateFlow(0f)
        override val near = MutableStateFlow(0f)
        override suspend fun microphone() = MicrophonePlace(PhoneEdge.TOP)
        /** 取消以后还要这么久才收拾完 */
        var tidying = 0L
        var answer = CompletableDeferred<HeadphoneResult>()
        val done = mutableListOf<String>()
        override suspend fun calibrate(headphones: String): HeadphoneResult {
            done += "calibrate $headphones"
            try {
                return answer.await()
            } finally {
                if (tidying > 0) withContext(NonCancellable) { delay(tidying) }
                done += "tidy"
            }
        }
        override fun skip(headphones: String) { done += "skip $headphones" }
        override fun compare(uncorrected: Boolean) { done += "compare $uncorrected" }

        val pairs = mutableListOf<TuningPair>()
        var choice: StateFlow<TuningSound>? = null
        /** 放不出声音，或者被打断 */
        var broken = CompletableDeferred<Unit>()
        var full = false
        override suspend fun listen(profile: HeadphoneProfile, pair: TuningPair, choice: StateFlow<TuningSound>) {
            pairs += pair
            this.choice = choice
            try {
                broken.await()
            } finally {
                done += "quiet"
            }
        }
        var kept = 0
        override suspend fun tune(profile: HeadphoneProfile, tuning: EarTuning): HeadphoneProfile? = profile.copy(tuned = tuning).takeUnless { full }.also { kept++ }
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
        assertTrue("tuning by ear comes next", model.state.value.next)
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
    fun `the picture shows where the microphone is`() = run { model -> assertEquals(MicrophonePlace(PhoneEdge.TOP), model.microphone.value) }

    /** 断开以后还说“校准好了”，接着点“校准前”就会作用到别的声音上 */
    @Test
    fun `a result goes away with its headphones`() = run { model ->
        port.headphones.value = HeadphoneStatus("AirPods", sampleProfile("AirPods"), skipped = false)
        runCurrent()
        model.compare(uncorrected = true)
        port.headphones.value = null
        runCurrent()
        assertEquals(HeadphoneCalibrationState(), model.state.value)
        assertEquals("compare false", port.done.last())
    }

    @Test
    fun `leaving the page ends the comparison`() = run { model ->
        port.headphones.value = HeadphoneStatus("AirPods", sampleProfile("AirPods"), skipped = false)
        runCurrent()
        model.compare(uncorrected = true)
        model.cancel()
        assertEquals("compare false", port.done.last())
        assertEquals(CalibrationPhase.DONE, model.state.value.phase)
        assertEquals(false, model.state.value.comparing)
    }

    /** 上一次还在还原音量时就开始下一次，音量和麦克风会被它弄乱 */
    @Test
    fun `a new measurement waits until the last one has tidied up`() = run { model ->
        port.tidying = 500
        model.start()
        runCurrent()
        model.cancel()
        model.start()
        advanceTimeBy(400)
        assertEquals(1, port.done.count { it.startsWith("calibrate") })
        assertEquals(CalibrationPhase.MEASURING, model.state.value.phase)
        advanceTimeBy(200)
        assertEquals(listOf("calibrate OPPO Enco X3", "tidy", "calibrate OPPO Enco X3"), port.done.filter { "compare" !in it })
    }

    /** 在这一页的列表里把正接着的这副删掉，不能还说它校准好了 */
    @Test
    fun `deleting the result of these headphones goes back to the start`() = run { model ->
        port.saved.value = listOf(sampleProfile())
        port.headphones.value = sampleHeadphones(calibrated = true)
        runCurrent()
        assertEquals(CalibrationPhase.DONE to 1, model.state.value.phase to model.saved.value.size)
        port.saved.value = emptyList()
        port.headphones.value = sampleHeadphones()
        runCurrent()
        assertEquals(CalibrationPhase.READY to 0, model.state.value.phase to model.saved.value.size)
    }

    /** 一直选更柔和的那个 */
    private fun TestScope.softer(model: HeadphoneCalibrationViewModel) {
        while (model.state.value.tuning != null) {
            val pair = port.pairs.last()
            fun bright(it: EarTuning) = it.presence + it.treble + it.bass
            model.answer(if (bright(pair.first) < bright(pair.second)) TuningAnswer.FIRST else TuningAnswer.SECOND)
            runCurrent()
        }
    }

    /** 除了答案明摆着的那几组，都说差不多 */
    private fun TestScope.same(model: HeadphoneCalibrationViewModel) {
        while (model.state.value.tuning != null) {
            val pair = port.pairs.last()
            val plain = listOf(pair.first, pair.second).any { it.presence == 6f }
            model.answer(if (!plain) TuningAnswer.SAME else if (pair.first == EarTuning()) TuningAnswer.FIRST else TuningAnswer.SECOND)
            runCurrent()
        }
    }

    private fun TestScope.tuning(model: HeadphoneCalibrationViewModel, profile: HeadphoneProfile = sampleProfile()) {
        port.headphones.value = sampleHeadphones().copy(profile = profile)
        runCurrent()
        model.tune()
        runCurrent()
    }

    @Test
    fun `comparing by ear keeps what was picked`() = run { model ->
        tuning(model)
        model.tune()
        val start = TuningState(number = 1, all = 17, playing = TuningSound.FIRST, heard = emptySet(), focus = port.pairs.single().focus)
        assertEquals(start, model.state.value.tuning)
        advanceTimeBy(1_300)
        assertEquals(start.copy(heard = setOf(TuningSound.FIRST)), model.state.value.tuning)
        model.hear(TuningSound.ORIGINAL)
        assertEquals(TuningSound.ORIGINAL, port.choice?.value)
        // 一划而过的不算听过
        model.hear(TuningSound.SECOND)
        advanceTimeBy(600)
        model.hear(TuningSound.FIRST)
        advanceTimeBy(1_300)
        assertEquals(false, model.state.value.tuning?.ready)
        model.hear(TuningSound.SECOND)
        advanceTimeBy(1_300)
        assertEquals(true, model.state.value.tuning?.ready)
        softer(model)
        assertEquals(17, port.pairs.size)
        assertEquals("every pair is silenced before the next", 17, port.done.count { it == "quiet" })
        assertEquals(CalibrationPhase.DONE to TuningEnd.TUNED, model.state.value.phase to model.state.value.tuned)
    }

    @Test
    fun `hearing no difference or not being able to save is told`() = run { model ->
        tuning(model)
        same(model)
        assertEquals(TuningEnd.SAME, model.state.value.tuned)
        port.full = true
        model.tune()
        runCurrent()
        softer(model)
        assertEquals(TuningEnd.STOPPED, model.state.value.tuned)
    }

    /** 一直点同一个，迟早会选错那组明摆着的；以前调过的要留着 */
    @Test
    fun `clicking without listening changes nothing`() = run { model ->
        tuning(model, sampleProfile().copy(tuned = EarTuning(presence = -1f)))
        while (model.state.value.tuning != null) {
            val pair = port.pairs.last()
            model.answer(if (pair.first.presence > pair.second.presence) TuningAnswer.FIRST else TuningAnswer.SECOND)
            runCurrent()
        }
        assertEquals(CalibrationPhase.DONE to TuningEnd.UNSURE, model.state.value.phase to model.state.value.tuned)
        assertEquals(0, port.kept)
    }

    /** 刚量完就接着微调；没听准还留在这一步，调好了或者跳过才往下走 */
    @Test
    fun `tuning by ear follows a measurement until it is done or skipped`() = run { model ->
        fun measure() {
            port.answer = CompletableDeferred(HeadphoneResult.Done(sampleProfile()))
            model.start()
            runCurrent()
            port.headphones.value = sampleHeadphones().copy(profile = sampleProfile())
            runCurrent()
        }
        measure()
        assertTrue(model.state.value.next)
        model.tune()
        runCurrent()
        port.broken.complete(Unit)
        runCurrent()
        assertEquals("it can be tried again", TuningEnd.STOPPED to true, model.state.value.tuned to model.state.value.next)
        port.broken = CompletableDeferred()
        model.tune()
        runCurrent()
        softer(model)
        assertEquals(TuningEnd.TUNED to false, model.state.value.tuned to model.state.value.next)
        for (started in listOf(false, true)) {
            measure()
            if (started) model.tune()
            runCurrent()
            model.skipTuning()
            runCurrent()
            assertEquals(CalibrationPhase.DONE to false, model.state.value.phase to model.state.value.next)
            assertNull(model.state.value.tuning)
            model.cancel()
            assertEquals("it does not ask again", false, model.state.value.next)
        }
    }

    /** 来电把声音抢走了 */
    @Test
    fun `losing the sound ends it without a change`() = run { model ->
        tuning(model)
        port.broken.complete(Unit)
        runCurrent()
        assertEquals(CalibrationPhase.DONE to TuningEnd.STOPPED, model.state.value.phase to model.state.value.tuned)
        assertNull(model.state.value.tuning)
    }

    /** 跳过、离开这一页、换了耳机，都要马上安静；以前调过的还在 */
    @Test
    fun `skipping, leaving and changing headphones stop the sound`() = run { model ->
        val before = sampleProfile().copy(tuned = EarTuning(presence = -1f))
        for (stop in listOf(model::skipTuning, model::cancel)) {
            tuning(model, before)
            stop()
            runCurrent()
            assertEquals("quiet", port.done.last())
            assertEquals(CalibrationPhase.DONE to TuningEnd.TUNED, model.state.value.phase to model.state.value.tuned)
        }
        tuning(model, before)
        port.headphones.value = null
        runCurrent()
        assertEquals("quiet", port.done.last { "compare" !in it })
        assertEquals(HeadphoneCalibrationState(), model.state.value)
        // 没有校准过的，没有可微调的
        model.tune()
        model.hear(TuningSound.SECOND)
        runCurrent()
        assertEquals(HeadphoneCalibrationState(), model.state.value)
    }

    @Test
    fun `calibrated headphones show their last result`() = run { model ->
        assertEquals(false, model.state.value.next)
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
