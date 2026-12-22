package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 完整说明收起后再留一帧余量, 确保收起动画的最后一帧已经画出
private const val STARTUP_POLICY_CONSENT_GAP_MILLIS = 32L

/** 隐私说明：读完倒计时才能同意，同意由宿主写入 */
@Stable
internal class StartupConsent(
    private val scope: CoroutineScope,
    private val acceptedState: State<Boolean>,
    private val remaining: IntState,
    private val policy: MutableState<Boolean>,
    private val accept: State<() -> Unit>
) {
    val accepted: Boolean get() = acceptedState.value
    val countdown: Int get() = remaining.intValue
    val policyOpen: Boolean get() = policy.value

    /** 收起完整说明时缩回入口卡片；同意以后入口卡片跟着旧页退场，不再缩回去 */
    var collapsesToEntry by mutableStateOf(true)
        private set

    /** 已经点了同意，正在等宿主写入 */
    var waiting by mutableStateOf(false)
        private set

    val canAgree: Boolean get() = !waiting && isStartupPrivacyAgreeEnabled(accepted, countdown)
    val progress: Float? get() = if (accepted) null else resolveStartupPrivacyCountdownProgress(countdown)

    fun openPolicy() {
        collapsesToEntry = true
        policy.value = true
    }

    fun closePolicy() {
        policy.value = false
    }

    fun leaveEntry() {
        collapsesToEntry = false
    }

    fun agree() {
        if (accepted || !canAgree) return
        waiting = true
        if (!policyOpen) {
            accept.value()
            return
        }
        collapsesToEntry = false
        closePolicy()
        // 同意后要创建平台会话, 那一帧比较重; 先让完整说明收完, 不和收起动画抢主线程
        scope.launch {
            delay((STARTUP_POLICY_DISMISS_MILLIS + STARTUP_POLICY_CONSENT_GAP_MILLIS).milliseconds)
            accept.value()
        }
    }

    /** 宿主写好以后返回 true 一次 */
    fun takeAnswer(): Boolean {
        if (!accepted || !waiting) return false
        waiting = false
        return true
    }
}

@Composable
internal fun rememberStartupConsent(accepted: Boolean, onAccept: () -> Unit, reading: Boolean): StartupConsent {
    val scope = rememberCoroutineScope()
    val acceptedState = rememberUpdatedState(accepted)
    val accept = rememberUpdatedState(onAccept)
    val policy = rememberSaveable { mutableStateOf(false) }
    val countdown = rememberStartupPrivacyCountdown(active = reading && !accepted)
    val remaining = remember { mutableIntStateOf(countdown) }.apply { intValue = countdown }
    return remember { StartupConsent(scope, acceptedState, remaining, policy, accept) }
}
