package moe.ouom.neriplayer.ui.dialog

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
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
import moe.ouom.neriplayer.core.update.AppUpdateConfirmation
import moe.ouom.neriplayer.core.update.AppUpdateManager
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.candidate
import moe.ouom.neriplayer.core.update.endsOffer
import moe.ouom.neriplayer.core.update.isBlockedFromGitHub
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateProgressBar
import moe.ouom.neriplayer.ui.screen.tab.settings.update.AppUpdateReleaseNotes
import moe.ouom.neriplayer.ui.screen.tab.settings.update.GitHubProxyConsentDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.update.formatUpdateSize
import moe.ouom.neriplayer.ui.screen.tab.settings.update.messageRes
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.util.saveSafely
import moe.ouom.neriplayer.util.platform.tryLaunch
import moe.ouom.neriplayer.util.platform.tryStartActivity

/** 现在不该弹出提醒，比如正在开车 */
internal val LocalPromptsHeldBack = compositionLocalOf<() -> Boolean> { { false } }

@Composable
internal fun appUpdatePresentationAllowed(isResumed: Boolean): Boolean = isResumed && !LocalPromptsHeldBack.current()

/**
 * 启动时的正式版更新提醒。只有开启更新检测、选择正式版通道且未跳过该版本时才会出现；
 * 同时负责在前台拉起系统安装确认页
 */
@Composable
internal fun StartupAppUpdatePrompt(canShowDialog: Boolean) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val manager = remember(context) { AppUpdateManager.get(context.applicationContext) }
    val scope = rememberStorageSafeScope()
    val isResumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(Lifecycle.State.RESUMED)
    var offer by remember { mutableStateOf<AppUpdateCandidate?>(null) }
    var dismissed by rememberSaveable { mutableStateOf(false) }
    val state by manager.state.collectAsState()
    val confirmation by manager.pendingConfirmation.collectAsState()
    val settings = rememberAutoSettingSpecRepository()
    val proxySetting = AutoSettingsSchema.appUpdate.gitHubProxyEnabled
    val proxyEnabled by remember(settings) { settings.flow(proxySetting) }.collectAsState(null)
    val proxyAddress by remember(settings) { settings.flow(AutoSettingsSchema.appUpdate.gitHubProxyAddress) }.collectAsState("")
    var offeringProxy by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(manager) {
        AppStartupWorkGate.awaitInteractiveContentOrTimeout()
        val check = manager.checkForStartupPrompt()
        offer = check.candidate
        if (check.offersProxy && manager.claimProxyOffer()) offeringProxy = true
    }
    // 等着显示的时候可能已经开了代理，或者重新检查成功了，这时不再提
    val proxyOfferEnded = proxyEnabled == true || !state.isBlockedFromGitHub
    LaunchedEffect(proxyOfferEnded) { if (proxyOfferEnded) offeringProxy = false }
    // 安装包下架后重试会重新检查，之后以新结果为准
    val found = state.candidate
    val offerEnded = state.endsOffer
    LaunchedEffect(found, offerEnded) {
        if (offerEnded) offer = null else if (offer != null && found != null) offer = found
    }

    AppUpdateConfirmationEffect(
        confirmation = confirmation,
        isResumed = isResumed,
        onConsumed = manager::consumeConfirmation,
        onApkResult = manager::onApkInstallerResult,
        onUnavailable = manager::onConfirmationUnavailable
    )

    // 保留检查结果和安装回调，退出驾驶模式后再显示
    if (!canShowDialog || !appUpdatePresentationAllowed(isResumed)) return
    if (offeringProxy && !proxyOfferEnded) {
        LaunchedEffect(manager) { saveSafely { manager.onProxyOfferShown() } }
        GitHubProxyConsentDialog(
            address = proxyAddress,
            onEnable = {
                offeringProxy = false
                scope.launch {
                    settings.set(proxySetting, true)
                    if (offer == null) {
                        val check = manager.recheckForStartupPrompt()
                        offer = check.candidate
                        // 用户刚刚同意开启代理，仍然不通时要告诉一声
                        check.error?.let { AppFeedback.show(context, resources.getString(it.messageRes()), SnackbarDuration.Long) }
                    } else {
                        manager.retryFailed()
                    }
                }
            },
            onDismiss = { offeringProxy = false }
        )
        return
    }

    val candidate = offer?.let { found ?: it } ?: return
    // 安装交给系统确认页后弹窗功成身退
    if (offerEnded || dismissed || state is AppUpdateState.Installing) return
    AppUpdatePromptDialog(
        candidate = candidate,
        state = state,
        onUpdate = manager::downloadAndInstall,
        onCancel = manager::cancelDownload,
        onRetry = manager::retryFailed,
        onSkip = {
            dismissed = true
            scope.launch { manager.skip(candidate) }
        },
        onDismiss = { dismissed = true },
        onUseProxy = { offeringProxy = true }.takeIf { proxyEnabled == false && state.isBlockedFromGitHub }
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
    onConsumed: (Intent) -> AppUpdateConfirmation?,
    onApkResult: (Boolean) -> Unit,
    onUnavailable: () -> Unit
) {
    val host = LocalActivity.current ?: LocalContext.current
    val openApk = if (LocalActivityResultRegistryOwner.current != null) {
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            onApkResult(it.resultCode == Activity.RESULT_OK)
        }
    } else null
    val allowed = appUpdatePresentationAllowed(isResumed)
    val heldBack = LocalPromptsHeldBack.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(confirmation, allowed, heldBack, lifecycle) {
        val intent = confirmation ?: return@LaunchedEffect
        // 消费后无法放回，启动前再确认这一帧里没有进入驾驶模式或退到后台
        if (!allowed || heldBack() || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val launched = when (onConsumed(intent)) {
            AppUpdateConfirmation.Session -> host.tryStartActivity(intent)
            AppUpdateConfirmation.Apk -> openApk?.tryLaunch(intent) == true
            null -> return@LaunchedEffect
        }
        if (!launched) onUnavailable()
    }
}

@Composable
internal fun AppUpdatePromptDialog(
    candidate: AppUpdateCandidate,
    state: AppUpdateState,
    onUpdate: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
    /** 下载因为 GitHub 不通而失败、又没开代理时才有值，此时它比“跳过此版本”更有用 */
    onUseProxy: (() -> Unit)? = null
) {
    val context = LocalContext.current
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
                    AppUpdateState.Checking -> Text(stringResource(R.string.app_update_status_checking))
                    is AppUpdateState.Failed -> Text(
                        text = stringResource(state.error.messageRes()),
                        color = MaterialTheme.colorScheme.error
                    )
                    else -> AppUpdateReleaseNotes(candidate.notes, showsLinks = !candidate.notesRelayed)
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
                else -> HapticTextButton(onClick = onUpdate, enabled = state != AppUpdateState.Checking) {
                    Text(stringResource(R.string.app_update_prompt_update))
                }
            }
        },
        // 次要操作只放一个按钮，Clean 弹窗按单个按钮撑满胶囊；暂不更新可点外部或返回关闭
        dismissButton = {
            if (state is AppUpdateState.Downloading) {
                HapticTextButton(onClick = onCancel) {
                    Text(stringResource(R.string.app_update_action_cancel))
                }
            } else if (onUseProxy != null) {
                HapticTextButton(onClick = onUseProxy) {
                    Text(stringResource(R.string.app_update_action_use_proxy))
                }
            } else {
                HapticTextButton(onClick = onSkip) {
                    Text(stringResource(R.string.app_update_prompt_skip))
                }
            }
        }
    )
}
