package moe.ouom.neriplayer.ui.onboarding

import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.component.overlay.ApplyOverlayWindowNavigationBarPolicy
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

/** 引导页自己的几个确认框 */
@Composable
internal fun StartupOnboardingDialogs(state: StartupOnboardingState) {
    state.session?.let { session ->
        StartupSessionDialogs(
            session = session,
            backupStepActive = state.navigator.current == StartupStep.BackupRestore,
            finishing = state.navigator.finishing
        )
    }
    val permissions = state.permissions
    if (permissions.warningVisible) {
        StartupNotificationPermissionWarningDialog(
            attempt = permissions.warningAttempt,
            onRequestPermission = permissions::requestNotification,
            onDismiss = permissions::dismissWarning
        )
    }
    if (state.leavingUnconnectedTo != null) {
        StartupConfirmDialog(
            texts = NoPlatformTexts,
            onConfirm = { state.leaveUnconnected(proceed = true) },
            onDismiss = { state.leaveUnconnected(proceed = false) }
        )
    }
    if (state.personalization.enhancedBlurPromptVisible) {
        StartupConfirmDialog(
            texts = EnhancedBlurTexts,
            onConfirm = { state.personalization.answerEnhancedBlurPrompt(enable = true) },
            onDismiss = { state.personalization.answerEnhancedBlurPrompt(enable = false) }
        )
    }
}

private class StartupDialogTexts(
    @param:StringRes val title: Int,
    @param:StringRes val message: Int,
    @param:StringRes val confirm: Int,
    @param:StringRes val dismiss: Int
)

private val NoPlatformTexts = StartupDialogTexts(
    title = AppR.string.onboarding_platforms_no_login_title,
    message = AppR.string.onboarding_platforms_no_login_desc,
    confirm = AppR.string.onboarding_platforms_no_login_continue,
    dismiss = AppR.string.onboarding_platforms_no_login_connect
)

private val EnhancedBlurTexts = StartupDialogTexts(
    title = AppR.string.onboarding_enhanced_blur_prompt_title,
    message = AppR.string.onboarding_enhanced_blur_prompt_desc,
    confirm = AppR.string.onboarding_enhanced_blur_prompt_enable,
    dismiss = AppR.string.onboarding_enhanced_blur_prompt_not_now
)

private val NotificationWarningTexts = StartupDialogTexts(
    title = AppR.string.onboarding_notification_permission_warning_title,
    message = AppR.string.onboarding_notification_permission_warning_desc,
    confirm = AppR.string.onboarding_notification_permission_request_again,
    dismiss = AppR.string.onboarding_notification_permission_skip
)

private val NotificationFinalWarningTexts = StartupDialogTexts(
    title = AppR.string.onboarding_notification_permission_final_warning_title,
    message = AppR.string.onboarding_notification_permission_final_warning_desc,
    confirm = AppR.string.onboarding_notification_permission_final_request,
    dismiss = AppR.string.onboarding_notification_permission_final_skip
)

/** 通知权限的二次确认只能通过按钮做决定, 点外部不会关闭, 避免误触直接跳过 */
internal val StartupNotificationWarningDialogProperties = DialogProperties(
    dismissOnBackPress = true,
    dismissOnClickOutside = false
)

@Composable
internal fun StartupNotificationPermissionWarningDialog(
    attempt: Int,
    onRequestPermission: () -> Unit,
    onDismiss: () -> Unit
) {
    val final = attempt >= STARTUP_NOTIFICATION_PERMISSION_WARNING_ATTEMPTS
    StartupConfirmDialog(
        texts = if (final) NotificationFinalWarningTexts else NotificationWarningTexts,
        onConfirm = onRequestPermission,
        onDismiss = onDismiss,
        properties = StartupNotificationWarningDialogProperties
    )
}

@Composable
private fun StartupConfirmDialog(
    texts: StartupDialogTexts,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    properties: DialogProperties = DialogProperties()
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = properties,
        title = { Text(stringResource(texts.title)) },
        text = { DialogMessage(stringResource(texts.message)) },
        confirmButton = {
            ApplyOverlayWindowNavigationBarPolicy()
            HapticTextButton(onClick = onConfirm) { Text(stringResource(texts.confirm)) }
        },
        dismissButton = { HapticTextButton(onClick = onDismiss) { Text(stringResource(texts.dismiss)) } }
    )
}
