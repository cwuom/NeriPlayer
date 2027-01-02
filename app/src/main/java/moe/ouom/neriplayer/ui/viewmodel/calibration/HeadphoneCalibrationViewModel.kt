package moe.ouom.neriplayer.ui.viewmodel.calibration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationEffect
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProblem
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationProgress
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneCalibration
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneResult
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneStatus
import moe.ouom.neriplayer.core.player.spatial.calibration.MicrophonePlace
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningAnswer
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningPair
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningQuestions
import moe.ouom.neriplayer.core.player.spatial.tuning.TuningSound
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HeadphoneProfile

internal enum class CalibrationPhase { READY, MEASURING, DONE }

internal data class HeadphoneCalibrationState(
    val phase: CalibrationPhase = CalibrationPhase.READY,
    /** 上一次没成的原因，重新开始后清掉 */
    val problem: CalibrationProblem? = null,
    val effect: CalibrationEffect? = null,
    /** 正在听没校准时的样子，离开页面就恢复 */
    val comparing: Boolean = false,
    /** 刚量完，接着就该戴上耳机微调；跳过或者调完以后才算全部做完 */
    val next: Boolean = false,
    /** 量完以后正在凭耳朵微调 */
    val tuning: TuningState? = null,
    val tuned: TuningEnd? = null
)

/** 页面要用到的那一小部分，测试里换成假的 */
internal interface HeadphoneCalibrationPort {
    val headphones: Flow<HeadphoneStatus?>
    val saved: Flow<List<HeadphoneProfile>>
    val progress: StateFlow<CalibrationProgress>
    val position: StateFlow<Float>
    val near: StateFlow<Float>
    suspend fun microphone(): MicrophonePlace
    suspend fun calibrate(headphones: String): HeadphoneResult
    fun skip(headphones: String)
    fun compare(uncorrected: Boolean)
    suspend fun listen(profile: HeadphoneProfile, pair: TuningPair, choice: StateFlow<TuningSound>)
    suspend fun tune(profile: HeadphoneProfile, tuning: EarTuning): HeadphoneProfile?
}

internal object AppHeadphoneCalibrationPort : HeadphoneCalibrationPort {
    override val headphones get() = HeadphoneCalibration.headphones
    override val saved get() = HeadphoneCalibration.saved
    override val progress get() = HeadphoneCalibration.progress
    override val position get() = HeadphoneCalibration.position
    override val near get() = HeadphoneCalibration.near
    override suspend fun microphone() = HeadphoneCalibration.microphone()
    override suspend fun calibrate(headphones: String) = HeadphoneCalibration.calibrate(headphones)
    override fun skip(headphones: String) { HeadphoneCalibration.skip(headphones) }
    override fun compare(uncorrected: Boolean) { HeadphoneCalibration.comparing = uncorrected }
    override suspend fun listen(profile: HeadphoneProfile, pair: TuningPair, choice: StateFlow<TuningSound>) = HeadphoneCalibration.listen(profile, pair, choice)
    override suspend fun tune(profile: HeadphoneProfile, tuning: EarTuning) = HeadphoneCalibration.tune(profile, tuning)
}

internal class HeadphoneCalibrationViewModel(private val port: HeadphoneCalibrationPort = AppHeadphoneCalibrationPort) : ViewModel() {
    private val mutableState = MutableStateFlow(HeadphoneCalibrationState())
    val state: StateFlow<HeadphoneCalibrationState> = mutableState.asStateFlow()
    val headphones: StateFlow<HeadphoneStatus?> = port.headphones.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val saved: StateFlow<List<HeadphoneProfile>> = port.saved.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val progress: StateFlow<CalibrationProgress> get() = port.progress
    val position: StateFlow<Float> get() = port.position
    val near: StateFlow<Float> get() = port.near

    val microphone: StateFlow<MicrophonePlace> = port::microphone.asFlow().stateIn(viewModelScope, SharingStarted.Eagerly, MicrophonePlace())

    private var measuring: Job? = null
    private var listening: Job? = null
    private var session: TuningSession? = null

    /** 在这一页刚量完、还没微调的耳机 */
    private var fresh: String? = null

    init {
        // 校准过的耳机，打开就是上次的结果；在这一页上换了耳机，或者把它的结果删了，也跟着换
        headphones.distinctUntilChangedBy { it?.name to (it?.profile != null) }.onEach { showLast(it) }.launchIn(viewModelScope)
    }

    private fun showLast(now: HeadphoneStatus?) {
        if (state.value.phase == CalibrationPhase.MEASURING) return
        stopTuning()
        // 断开以后不能还说它校准好了；为什么没量成要留着
        if (now == null) return if (state.value.phase == CalibrationPhase.DONE) again() else Unit
        compare(uncorrected = false)
        mutableState.value = now.profile?.let(::done) ?: HeadphoneCalibrationState()
    }

    private fun done(profile: HeadphoneProfile) =
        HeadphoneCalibrationState(
            CalibrationPhase.DONE, effect = CalibrationEffect(profile.ears, profile.checked.ifEmpty { null }),
            next = profile.headphones == fresh,
            tuned = TuningEnd.TUNED.takeIf { profile.tuned != EarTuning() }
        )

    /** 要先有录音权限 */
    fun start() {
        val name = headphones.value?.name ?: return fail(CalibrationProblem.INTERRUPTED)
        if (measuring?.isActive == true) return
        compare(uncorrected = false)
        mutableState.value = HeadphoneCalibrationState(CalibrationPhase.MEASURING)
        val before = measuring
        measuring = viewModelScope.launch {
            // 上一次还在还原音量、关麦克风，等它收拾完，不然两次会混在一起
            before?.join()
            val watch = launch { headphones.collectLatest { stopWithout(name, it) } }
            conclude(port.calibrate(name))
            watch.cancel()
        }
    }

    /** 耳机断开后声音会改从扬声器出来，要停；状态偶尔会跳一下，隔一会儿还是这样才算 */
    private suspend fun stopWithout(name: String, now: HeadphoneStatus?) {
        if (now?.name == name) return
        delay(GONE_MS)
        cancelWith(CalibrationProblem.INTERRUPTED)
    }

    private fun conclude(result: HeadphoneResult) = when (result) {
        is HeadphoneResult.Done -> {
            fresh = result.profile.headphones
            mutableState.value = done(result.profile)
        }
        is HeadphoneResult.Failed -> fail(result.problem)
    }

    /** 没给录音权限 */
    fun refuse() = fail(CalibrationProblem.NO_MICROPHONE)

    private fun fail(problem: CalibrationProblem) {
        mutableState.value = HeadphoneCalibrationState(problem = problem)
    }

    private fun cancelWith(problem: CalibrationProblem?) {
        val running = measuring?.takeIf { it.isActive } ?: return
        mutableState.value = HeadphoneCalibrationState(problem = problem)
        running.cancel(CancellationException("calibration stopped"))
    }

    /** 点了取消，或者离开了这一页：在后台录不到音，也不能一直放着没校准的声音 */
    fun cancel() {
        compare(uncorrected = false)
        stopTuning()
        cancelWith(problem = null)
    }

    /** 从结果回到准备的样子 */
    fun again() {
        compare(uncorrected = false)
        mutableState.value = HeadphoneCalibrationState()
    }

    fun skip() {
        headphones.value?.takeIf { it.profile == null }?.let { port.skip(it.name) }
    }

    fun compare(uncorrected: Boolean) {
        port.compare(uncorrected)
        mutableState.value = state.value.copy(comparing = uncorrected)
    }

    /** 量完以后戴上耳机，凭耳朵再调一点 */
    fun tune() {
        val profile = headphones.value?.profile ?: return
        if (state.value.tuning != null) return
        compare(uncorrected = false)
        val before = listening
        val asking = TuningSession(port, profile) { mutableState.value = state.value.copy(tuning = it, tuned = null) }
        session = asking
        listening = viewModelScope.launch {
            before?.join()
            mutableState.value = finished(profile, asking.run())
        }
    }

    /** 听准了才存；没听准、中途断了、存不下，都留着原来的 */
    private suspend fun finished(profile: HeadphoneProfile, asked: TuningQuestions?): HeadphoneCalibrationState {
        if (asked?.unsure == true) return done(profile).copy(tuned = TuningEnd.UNSURE)
        val kept = asked?.let { port.tune(profile, it.found) } ?: return done(profile).copy(tuned = TuningEnd.STOPPED)
        fresh = null
        return done(kept).copy(tuned = if (kept.tuned == EarTuning()) TuningEnd.SAME else TuningEnd.TUNED)
    }

    /** 停下以后按钮还在淡出，这时碰到不能又开始 */
    fun hear(sound: TuningSound) {
        if (state.value.tuning != null) session?.hear(sound)
    }

    fun answer(answer: TuningAnswer) { session?.answer(answer) }

    /** 不微调也行，这次不再问 */
    fun skipTuning() {
        fresh = null
        stopTuning()
        mutableState.value = state.value.copy(next = false)
    }

    /** 离开了这一页，或者换了耳机：调到一半的不算，以前调过的还在 */
    fun stopTuning() {
        listening?.cancel()
        if (state.value.tuning == null) return
        mutableState.value = headphones.value?.profile?.let(::done) ?: HeadphoneCalibrationState()
    }

    override fun onCleared() = port.compare(uncorrected = false)

    private companion object {
        const val GONE_MS = 600L
    }
}
