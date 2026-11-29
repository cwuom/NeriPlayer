package moe.ouom.neriplayer.ui.dialog

import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.startup.AppStartupWorkGate
import moe.ouom.neriplayer.core.update.AppUpdateCandidate
import moe.ouom.neriplayer.core.update.AppUpdateManager
import moe.ouom.neriplayer.core.update.AppUpdateNotes
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateNoteBullet
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateProgressBar
import moe.ouom.neriplayer.ui.screen.tab.settings.update.formatUpdateSize
import moe.ouom.neriplayer.ui.screen.tab.settings.update.messageRes
import moe.ouom.neriplayer.util.platform.tryStartActivity

/**
 * 启动时的正式版更新提醒。只有开启更新检测、选择正式版通道且未跳过该版本时才会出现；
 * 同时负责在前台拉起系统安装确认页
 */
@Composable
internal fun StartupAppUpdatePrompt(canShowDialog: Boolean) {
    val context = LocalContext.current
    val manager = remember(context) { AppUpdateManager.get(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val isResumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(Lifecycle.State.RESUMED)
    var offer by remember { mutableStateOf<AppUpdateCandidate?>(null) }
    var dismissed by rememberSaveable { mutableStateOf(false) }
    val state by manager.state.collectAsState()
    val confirmation by manager.pendingConfirmation.collectAsState()

    LaunchedEffect(manager) {
        AppStartupWorkGate.awaitInteractiveContentOrTimeout()
        offer = manager.checkForStartupPrompt()
    }

    AppUpdateConfirmationEffect(
        confirmation = confirmation,
        isResumed = isResumed,
        onConsumed = manager::consumeConfirmation,
        onUnavailable = manager::onConfirmationUnavailable
    )

    val candidate = offer ?: return
    // 安装交给系统确认页后弹窗功成身退
    if (dismissed || !canShowDialog || !isResumed || state is AppUpdateState.Installing) return
    AppUpdatePromptDialog(
        candidate = candidate,
        state = state,
        onUpdate = manager::downloadAndInstall,
        onCancel = manager::cancelDownload,
        onRetry = manager::retryInstall,
        onSkip = {
            dismissed = true
            scope.launch { manager.skip(candidate) }
        },
        onDismiss = { dismissed = true }
    )
}

/**
 * 前台时拉起系统安装确认页。应用语言和一加密度修正会把 LocalContext 换成配置 Context，
 * 从它直接启动 Activity 会因缺少 FLAG_ACTIVITY_NEW_TASK 崩溃，所以优先用宿主 Activity
 */
@Composable
internal fun AppUpdateConfirmationEffect(
    confirmation: Intent?,
    isResumed: Boolean,
    onConsumed: (Intent) -> Unit,
    onUnavailable: () -> Unit
) {
    val host = LocalActivity.current ?: LocalContext.current
    LaunchedEffect(confirmation, isResumed) {
        val intent = confirmation ?: return@LaunchedEffect
        if (!isResumed) return@LaunchedEffect
        onConsumed(intent)
        if (!host.tryStartActivity(intent)) onUnavailable()
    }
}

@Composable
private fun AppUpdatePromptDialog(
    candidate: AppUpdateCandidate,
    state: AppUpdateState,
    onUpdate: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val headlines = remember(candidate.notes) { AppUpdateNotes.headlines(AppUpdateNotes.parse(candidate.notes)) }
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_update_prompt_title)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = candidate.version,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                val full = formatUpdateSize(context, candidate.apk.size)
                val size = candidate.delta?.let {
                    stringResource(R.string.app_update_size_delta, formatUpdateSize(context, it.size), full)
                } ?: stringResource(R.string.app_update_size_full, full)
                Text(
                    text = stringResource(R.string.app_update_current_version, BuildConfig.VERSION_NAME) + "\n" + size,
                    style = MaterialTheme.typography.bodySmall
                )
                when (state) {
                    is AppUpdateState.Downloading -> AppUpdateProgressBar(state.progress)
                    is AppUpdateState.Failed -> Text(
                        text = stringResource(state.error.messageRes()),
                        color = MaterialTheme.colorScheme.error
                    )
                    else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        headlines.forEach { AppUpdateNoteBullet(it) }
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is AppUpdateState.Downloading -> HapticTextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.app_update_prompt_background))
                }
                is AppUpdateState.Failed -> HapticTextButton(onClick = onRetry) {
                    Text(stringResource(R.string.app_update_action_retry))
                }
                else -> HapticTextButton(onClick = onUpdate) {
                    Text(stringResource(R.string.app_update_prompt_update))
                }
            }
        },
        dismissButton = {
            Row {
                if (state is AppUpdateState.Downloading) {
                    HapticTextButton(onClick = onCancel) {
                        Text(stringResource(R.string.app_update_action_cancel))
                    }
                } else {
                    HapticTextButton(onClick = onSkip) {
                        Text(stringResource(R.string.app_update_prompt_skip))
                    }
                    HapticTextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.app_update_prompt_later))
                    }
                }
            }
        }
    )
}
