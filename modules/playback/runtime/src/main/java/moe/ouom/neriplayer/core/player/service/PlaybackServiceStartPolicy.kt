package moe.ouom.neriplayer.core.player.service

import androidx.lifecycle.Lifecycle

internal const val APP_BOOTSTRAP_START_SOURCE = "app_bootstrap"

/** minSdk 28 起后台只能走前台服务启动，只有已恢复的前台界面能直接 startService */
internal fun shouldUseForegroundServiceStart(callerHasResumedUi: Boolean): Boolean = !callerHasResumedUi

fun canUseDirectPlaybackServiceStart(
    isFinishing: Boolean,
    isDestroyed: Boolean,
    lifecycleState: Lifecycle.State?,
    hasWindowFocus: Boolean
): Boolean {
    if (isFinishing || isDestroyed) {
        return false
    }
    return lifecycleState?.isAtLeast(Lifecycle.State.RESUMED) == true && hasWindowFocus
}

internal fun isServiceStartNotAllowedFailure(error: Throwable): Boolean {
    if (error !is IllegalStateException) {
        return false
    }
    val simpleName = error::class.java.simpleName
    if (
        simpleName == "BackgroundServiceStartNotAllowedException" ||
        simpleName == "ForegroundServiceStartNotAllowedException"
    ) {
        return true
    }
    return error.message?.contains("Not allowed to start service") == true
}
