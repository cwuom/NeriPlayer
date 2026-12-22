package moe.ouom.neriplayer.ui.onboarding

import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration

/** 走到哪一步、能不能前进后退 */
@Stable
internal class StartupNavigator(
    private val selected: MutableState<StartupStep>,
    private val sequence: State<List<StartupStep>>,
    private val consented: State<Boolean>,
    private val now: () -> Long = SystemClock::uptimeMillis
) {
    private var changedAt = 0L

    val steps: List<StartupStep> get() = sequence.value

    /** 按步骤而不是下标保存，旋转后序列长度变化也能停在原来那一步 */
    val current: StartupStep get() = resolveStartupStepInSequence(selected.value, steps)
    val index: Int get() = steps.indexOf(current)
    val following: StartupStep get() = steps[(index + 1).coerceAtMost(steps.lastIndex)]

    /** 正在播放进入应用前的庆祝动画，不能再翻页 */
    var finishing by mutableStateOf(false)
        private set
    var celebrationOrigin by mutableStateOf<Offset?>(null)
        private set

    val canGoBack: Boolean get() = canNavigateStartupOnboardingBack(finishing, index)

    /** 刚翻过页的一瞬间是 false，双击不会越过一步 */
    val acceptsTaps: Boolean get() = canNavigateStartupOnboardingStep(finishing, now() - changedAt)

    fun goTo(step: StartupStep) {
        if (finishing || step == current || step !in steps) return
        if (!canEnterStartupStep(step, consented.value)) return
        changedAt = now()
        selected.value = step
    }

    fun back() {
        if (canGoBack) goTo(steps[index - 1])
    }

    fun celebrate(origin: Offset?) {
        finishing = true
        celebrationOrigin = origin
    }

    fun stopCelebrating() {
        finishing = false
        celebrationOrigin = null
    }

    /** 横屏落到合并后的一步时同步回去, 再转回竖屏不会跳到用户没选过的歌词步骤 */
    internal fun settle() {
        selected.value = current
    }
}

@Composable
internal fun rememberStartupNavigator(consented: Boolean): StartupNavigator {
    val configuration = LocalConfiguration.current
    val tabletLandscape = isStartupTabletLandscape(
        isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
        smallestScreenWidthDp = configuration.smallestScreenWidthDp
    )
    val selected = rememberSaveable { mutableStateOf(StartupStep.Language) }
    val sequence = rememberUpdatedState(remember(tabletLandscape) { startupStepsFor(tabletLandscape) })
    val accepted = rememberUpdatedState(consented)
    val navigator = remember { StartupNavigator(selected, sequence, accepted) }
    LaunchedEffect(navigator.current) { navigator.settle() }
    return navigator
}
