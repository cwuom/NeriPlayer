package moe.ouom.neriplayer.ui.screen.nowplaying

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar

private val PreviewNoticeToolbarClearance = 100.dp

/**
 * 引导的示例播放页不执行会改动真实数据的操作，点按后用按钮名称说明何时可用。
 * 真实播放页返回空，调用方据此执行原本的操作。
 */
@Composable
internal fun rememberPreviewNotice(snackbarHostState: SnackbarHostState): ((Int) -> Unit)? {
    val playbackSource = LocalNowPlayingPlaybackSource.current
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val notice = remember(scope, resources, snackbarHostState) {
        PreviewNotice(scope, resources, snackbarHostState)
    }
    return if (playbackSource.secondaryActionsEnabled) null else notice
}

/** 示例播放页的提示抬到底部工具栏上方，看完一个按钮可以马上点下一个 */
@Composable
internal fun previewNoticeBottomPadding(): Dp =
    if (LocalNowPlayingPlaybackSource.current.secondaryActionsEnabled) 0.dp else PreviewNoticeToolbarClearance

/** 连着点不同的按钮时马上换成最新一条，不排队；重复点同一个按钮不会让提示闪一下。 */
private class PreviewNotice(
    private val scope: CoroutineScope,
    private val resources: Resources,
    private val snackbarHostState: SnackbarHostState
) : (Int) -> Unit {
    private var shownTitle = 0
    private var showing: Job? = null

    override fun invoke(@StringRes titleRes: Int) {
        if (showing?.isActive == true && shownTitle == titleRes) return
        showing?.cancel()
        shownTitle = titleRes
        val message = resources.getString(AppR.string.onboarding_preview_button_notice, resources.getString(titleRes))
        showing = scope.launch { snackbarHostState.showNeriSnackbar(message) }
    }
}
