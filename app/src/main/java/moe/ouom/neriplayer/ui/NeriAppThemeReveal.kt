package moe.ouom.neriplayer.ui

import android.app.Activity
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.settings.appearance.ThemeMode
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.theme.reveal.THEME_REVEAL_WATCHDOG_DELAY_MILLIS
import moe.ouom.neriplayer.ui.theme.reveal.awaitStableDraw
import moe.ouom.neriplayer.ui.theme.reveal.captureThemeRevealSnapshot
import moe.ouom.neriplayer.ui.theme.reveal.resolveThemeToggleTarget
import moe.ouom.neriplayer.ui.theme.reveal.shouldBlockThemeModeChange
import moe.ouom.neriplayer.ui.theme.reveal.shouldReverseThemeReveal
import kotlin.time.Duration.Companion.milliseconds

/**
 * 主题切换揭示动画的状态，以及写入前先生效的待定明暗偏好
 * 快照令牌在每次清理和新的截图时递增，旧协程据此放弃过期结果
 */
@Stable
internal class AppThemeRevealState {
    var pendingFollowSystemDark by mutableStateOf<Boolean?>(null)
    var pendingForceDark by mutableStateOf<Boolean?>(null)
    var snapshot by mutableStateOf<ImageBitmap?>(null)
    var originWindow by mutableStateOf<Offset?>(null)
    var startRadiusPx by mutableFloatStateOf(0f)
    var fallbackColorArgb by mutableStateOf<Int?>(null)
    var reverse by mutableStateOf(false)
    var captureInFlight by mutableStateOf(false)
    var captureJob by mutableStateOf<Job?>(null)
    var captureToken by mutableIntStateOf(0)
    var modeWriteInFlight by mutableStateOf(false)

    val active: Boolean
        get() = originWindow != null && fallbackColorArgb != null

    /** 揭示快照完全遮住界面时颜色直接落到目标值，避免与扩散动画争抢帧 */
    val animatesThemeColors: Boolean
        get() = snapshot == null

    /** 写入完成前用待定值决定明暗，偏好读回后再回到持久值 */
    fun resolveFollowSystemDark(stored: Boolean): Boolean = pendingFollowSystemDark ?: stored

    fun resolveForceDark(stored: Boolean): Boolean = pendingForceDark ?: stored

    fun clearVisualState() {
        snapshot = null
        originWindow = null
        startRadiusPx = 0f
        fallbackColorArgb = null
    }

    fun clearPendingModeChange() {
        pendingFollowSystemDark = null
        pendingForceDark = null
    }

    fun clear() {
        captureToken += 1
        captureJob?.cancel()
        captureJob = null
        captureInFlight = false
        modeWriteInFlight = false
        clearPendingModeChange()
        clearVisualState()
    }

    fun finish(captureToken: Int) {
        if (this.captureToken == captureToken) {
            clearVisualState()
        }
    }
}

/**
 * 处理设置页发起的明暗切换：明暗不变时直接写偏好，否则先截图再写入并播放揭示动画
 * 已保留的主页场景可能持有旧回调，所以点击时读取的是最近一次组合的主题状态
 */
internal class AppThemeModeRequester(
    private val reveal: AppThemeRevealState,
    private val repo: SettingsRepository,
    private val scope: CoroutineScope,
    private val activity: Activity?,
    private val rootView: View,
    private val lifecycleOwner: LifecycleOwner,
    latestThemeMode: State<ThemeMode>,
    latestIsDark: State<Boolean>,
    latestSystemDark: State<Boolean>,
    latestThemeBackgroundArgb: State<Int>,
    latestThemeRevealActive: State<Boolean>
) {
    private val latestThemeMode by latestThemeMode
    private val latestIsDark by latestIsDark
    private val latestSystemDark by latestSystemDark
    private val latestThemeBackgroundArgb by latestThemeBackgroundArgb
    private val latestThemeRevealActive by latestThemeRevealActive

    fun requestThemeModeChange(
        targetMode: ThemeMode,
        originInWindow: Offset,
        startRadiusPx: Float
    ) {
        if (
            shouldBlockThemeModeChange(
                captureInFlight = reveal.captureInFlight,
                writeInFlight = reveal.modeWriteInFlight,
                revealActive = latestThemeRevealActive,
                hasPendingThemePreference = reveal.pendingFollowSystemDark != null ||
                        reveal.pendingForceDark != null
            )
        ) {
            return
        }

        if (targetMode == latestThemeMode) {
            return
        }

        val nextFollowSystemDark = targetMode.followSystemDark
        val nextForceDark = targetMode.forceDark
        val nextDark = targetMode.resolveUseDark(latestSystemDark)
        if (nextDark == latestIsDark) {
            reveal.modeWriteInFlight = true
            scope.launch {
                try {
                    repo.setThemeMode(
                        followSystemDark = nextFollowSystemDark,
                        forceDark = nextForceDark
                    )
                } finally {
                    reveal.modeWriteInFlight = false
                }
            }
            return
        }

        val captureView = activity?.window?.decorView?.rootView ?: rootView.rootView
        val captureToken = reveal.captureToken + 1
        reveal.captureToken = captureToken
        reveal.captureInFlight = true

        val captureJob = scope.launch {
            var themeWriteStarted = false
            var themeWriteCompleted = false
            try {
                awaitStableDraw(captureView)
                val snapshot = runCatching {
                    captureThemeRevealSnapshot(
                        activity = activity,
                        fallbackView = captureView
                    )
                }.getOrNull()
                val lifecycleActive = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                val activityValid = activity == null || (!activity.isFinishing && !activity.isDestroyed)
                if (reveal.captureToken != captureToken || !lifecycleActive || !activityValid) {
                    return@launch
                }

                reveal.clearVisualState()
                reveal.snapshot = snapshot
                reveal.fallbackColorArgb = latestThemeBackgroundArgb
                reveal.originWindow = originInWindow
                reveal.startRadiusPx = startRadiusPx.coerceAtLeast(1f)
                reveal.reverse = shouldReverseThemeReveal(nextDark)
                reveal.pendingFollowSystemDark = nextFollowSystemDark
                reveal.pendingForceDark = nextForceDark
                reveal.modeWriteInFlight = true
                themeWriteStarted = true
                repo.setThemeMode(
                    followSystemDark = nextFollowSystemDark,
                    forceDark = nextForceDark
                )
                themeWriteCompleted = true
            } finally {
                if (reveal.captureToken == captureToken) {
                    if (themeWriteStarted && !themeWriteCompleted) {
                        reveal.clearPendingModeChange()
                        reveal.clearVisualState()
                    }
                    reveal.captureJob = null
                    reveal.captureInFlight = false
                    reveal.modeWriteInFlight = false
                }
            }
        }
        reveal.captureJob = captureJob
    }

    fun requestThemeToggle(originInWindow: Offset, startRadiusPx: Float) {
        val targetMode = resolveThemeToggleTarget(latestIsDark)
        requestThemeModeChange(
            targetMode = targetMode,
            originInWindow = originInWindow,
            startRadiusPx = startRadiusPx
        )
    }
}

/**
 * 揭示动画结束前不通知窗口底色变化；揭示超时由看门狗兜底收尾
 * 主题背景色取自外层主题，与截图时铺底的颜色一致
 */
@Composable
internal fun rememberAppThemeModeRequester(
    reveal: AppThemeRevealState,
    repo: SettingsRepository,
    scope: CoroutineScope,
    activity: Activity?,
    rootView: View,
    lifecycleOwner: LifecycleOwner,
    themeMode: ThemeMode,
    isDark: Boolean,
    systemDark: Boolean,
    onIsDarkChanged: (Boolean) -> Unit
): AppThemeModeRequester {
    val currentThemeBackgroundArgb = MaterialTheme.colorScheme.background.toArgb()
    val latestThemeMode = rememberUpdatedState(themeMode)
    val latestIsDark = rememberUpdatedState(isDark)
    val latestSystemDark = rememberUpdatedState(systemDark)
    val latestThemeBackgroundArgb = rememberUpdatedState(currentThemeBackgroundArgb)
    val themeRevealActive = reveal.active
    val latestThemeRevealActive = rememberUpdatedState(themeRevealActive)

    LaunchedEffect(isDark, themeRevealActive, reveal.captureInFlight) {
        if (!themeRevealActive && !reveal.captureInFlight) {
            onIsDarkChanged(isDark)
        }
    }

    val activeThemeRevealToken = reveal.captureToken
    LaunchedEffect(themeRevealActive, activeThemeRevealToken) {
        if (!themeRevealActive) {
            return@LaunchedEffect
        }
        delay(THEME_REVEAL_WATCHDOG_DELAY_MILLIS.milliseconds)
        reveal.finish(activeThemeRevealToken)
    }

    return remember(reveal, repo, scope, activity, rootView, lifecycleOwner) {
        AppThemeModeRequester(
            reveal = reveal,
            repo = repo,
            scope = scope,
            activity = activity,
            rootView = rootView,
            lifecycleOwner = lifecycleOwner,
            latestThemeMode = latestThemeMode,
            latestIsDark = latestIsDark,
            latestSystemDark = latestSystemDark,
            latestThemeBackgroundArgb = latestThemeBackgroundArgb,
            latestThemeRevealActive = latestThemeRevealActive
        )
    }
}
