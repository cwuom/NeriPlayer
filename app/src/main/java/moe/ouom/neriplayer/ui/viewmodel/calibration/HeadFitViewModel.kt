package moe.ouom.neriplayer.ui.viewmodel.calibration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.Random
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.spatial.fit.FitResult
import moe.ouom.neriplayer.core.player.spatial.fit.FitRound
import moe.ouom.neriplayer.core.player.spatial.fit.FitRounds
import moe.ouom.neriplayer.core.player.spatial.fit.FitSound
import moe.ouom.neriplayer.core.player.spatial.fit.HeadFit
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.SpatialTasteEditor
import moe.ouom.neriplayer.ui.util.saveSafely

/** 没调成，和听得准不准无关 */
internal enum class HeadFitProblem { STOPPED, NOT_SAVED }

internal data class HeadFitState(
    /** 正在拖的这一次，为空就是还没开始，或者已经调完 */
    val round: FitRound? = null,
    /** 滑块现在在哪里 */
    val at: Float = 0f,
    /** 拖过才能回答 */
    val moved: Boolean = false,
    /** 前面几次答的，真表示左边 */
    val answers: List<Boolean> = emptyList(),
    val result: FitResult? = null,
    val problem: HeadFitProblem? = null
)

/** 页面要用到的那一小部分，测试里换成假的 */
internal interface HeadFitPort {
    val onHeadphones: Flow<Boolean>
    suspend fun play(sound: StateFlow<FitSound>)

    /** 存不下时返回假 */
    suspend fun keep(head: Float): Boolean
}

internal object AppHeadFitPort : HeadFitPort {
    override val onHeadphones get() = HeadFit.onHeadphones
    override suspend fun play(sound: StateFlow<FitSound>) = HeadFit.play(sound)
    override suspend fun keep(head: Float) = saveSafely { SpatialTasteEditor.inTurn { HeadFit.keep(head) } }
}

/** 一次一次地拖和答，答完自动算出来存好 */
internal class HeadFitViewModel(private val port: HeadFitPort = AppHeadFitPort, private val random: Random = Random()) : ViewModel() {
    private val mutableState = MutableStateFlow(HeadFitState())
    val state: StateFlow<HeadFitState> = mutableState.asStateFlow()
    val onHeadphones: StateFlow<Boolean> = port.onHeadphones.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private lateinit var rounds: FitRounds
    private var playing: Job? = null

    fun start() {
        if (state.value.round != null || !onHeadphones.value) return
        rounds = FitRounds(random)
        val first = rounds.now ?: return
        val sound = MutableStateFlow(FitSound.of(first, 0f))
        mutableState.value = HeadFitState(first)
        val before = playing
        playing = viewModelScope.launch {
            // 上一次的声音还在收尾，等它停了再放，不然会叠在一起
            before?.join()
            launch { mutableState.collect { now -> now.round?.let { sound.value = FitSound.of(it, now.at) } } }
            launch { onHeadphones.collectLatest { stopWithout(it) } }
            port.play(sound)
            end(HeadFitState(problem = HeadFitProblem.STOPPED))
        }
    }

    /** 耳机断开后声音会改从扬声器出来，要停；状态偶尔会跳一下，隔一会儿还是这样才算 */
    private suspend fun stopWithout(worn: Boolean) {
        if (worn) return
        delay(GONE_MS)
        end(HeadFitState(problem = HeadFitProblem.STOPPED))
    }

    private fun end(state: HeadFitState) {
        mutableState.value = state
        playing?.cancel()
    }

    fun drag(at: Float) {
        val now = state.value
        if (now.round != null) mutableState.value = now.copy(at = at, moved = true)
    }

    /** 拖好了，听着在左边或者右边 */
    fun answer(left: Boolean) {
        val now = state.value
        if (now.round == null || !now.moved) return
        rounds.answer(now.at, left)
        val answers = now.answers + left
        val next = rounds.now
        if (next != null) {
            mutableState.value = HeadFitState(next, answers = answers)
            return
        }
        val result = rounds.result
        end(HeadFitState(answers = answers, result = result))
        if (result is FitResult.Fitted) viewModelScope.launch {
            if (!port.keep(result.head) && state.value.result == result) mutableState.value = HeadFitState(problem = HeadFitProblem.NOT_SAVED)
        }
    }

    /** 点了取消，或者离开了这一页；调到一半的不算，调完的留着 */
    fun cancel() {
        if (state.value.round != null) end(HeadFitState())
    }

    private companion object {
        const val GONE_MS = 600L
    }
}
