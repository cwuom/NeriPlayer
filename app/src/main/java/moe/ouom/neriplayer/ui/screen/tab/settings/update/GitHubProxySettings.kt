package moe.ouom.neriplayer.ui.screen.tab.settings.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.isBlockedFromGitHub
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import moe.ouom.neriplayer.network.proxy.GitHubProxyPreference
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChevron
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsChoiceRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

private const val DISABLED_ROW_ALPHA = 0.5f

internal fun List<GitHubProxy>.hostNames(): String = joinToString { it.host }

/** 开启前要说清的几件事：用在哪里、由谁提供、能看到什么；电视界面也用这几段 */
@Composable
internal fun gitHubProxyConsentTexts(address: String): List<String> = listOf(
    stringResource(R.string.github_proxy_consent_use),
    stringResource(R.string.github_proxy_consent_third_party, GitHubProxyPreference.choices(address).hostNames()),
    stringResource(R.string.github_proxy_consent_signature)
)

/** 更新页、启动提醒和模型下载共用 */
@Composable
internal fun GitHubProxyConsentDialog(address: String, onEnable: () -> Unit, onDismiss: () -> Unit) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.github_proxy_consent_title)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                gitHubProxyConsentTexts(address).forEach { Text(it) }
            }
        },
        confirmButton = {
            HapticTextButton(onClick = onEnable) { Text(stringResource(R.string.github_proxy_consent_confirm)) }
        },
        dismissButton = {
            HapticTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        }
    )
}

/**
 * 模型因为连不上 GitHub 而下载失败时用。[content] 得到的 ask 在没有开启代理时才有值，调用后先说明代理由谁提供，
 * 用户同意、设置存好以后才调用 [onEnabled]
 *
 * 后台会自动重试，失败说明和按钮随时可能换成进度；这一层要一直留着，用户正在看的说明才不会跟着消失
 */
@Composable
internal fun GitHubProxyOffer(onEnabled: () -> Unit, content: @Composable (ask: (() -> Unit)?) -> Unit) {
    val repository = rememberAutoSettingSpecRepository()
    val schema = AutoSettingsSchema.appUpdate
    val enabled by remember(repository) { repository.flow(schema.gitHubProxyEnabled) }.collectAsState(null)
    val address by remember(repository) { repository.flow(schema.gitHubProxyAddress) }.collectAsState("")
    val scope = rememberStorageSafeScope()
    var asking by rememberSaveable { mutableStateOf(false) }

    content({ asking = true }.takeIf { enabled == false })
    if (asking) {
        GitHubProxyConsentDialog(
            address = address,
            onEnable = {
                asking = false
                scope.launch {
                    repository.set(schema.gitHubProxyEnabled, true)
                    onEnabled()
                }
            },
            onDismiss = { asking = false }
        )
    }
}

/** 停留在更新页期间第一次因为 GitHub 不通而失败时主动提示；进页面前就有的旧失败只留按钮 */
@Composable
internal fun GitHubBlockedEffect(states: StateFlow<AppUpdateState>, proxyEnabled: Boolean?, onBlocked: () -> Unit) {
    val enabled by rememberUpdatedState(proxyEnabled)
    val blocked by rememberUpdatedState(onBlocked)
    LaunchedEffect(states) {
        states.drop(1).first { it.isBlockedFromGitHub && enabled == false }
        blocked()
    }
}

@Composable
internal fun GitHubProxySettings(
    enabled: Boolean,
    address: String,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onAddressChange: (String) -> Unit
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val schema = AutoSettingsSchema.appUpdate
    AutoSettingSpecSwitchItem(
        setting = schema.gitHubProxyEnabled,
        checked = enabled,
        onCheckedChange = { if (it) onEnable() else onDisable() }
    )
    AutoSettingSpecListItem(
        setting = schema.gitHubProxyAddress,
        modifier = Modifier.alpha(if (enabled) 1f else DISABLED_ROW_ALPHA),
        enabled = enabled,
        supportingContent = {
            Text(GitHubProxy.parse(address)?.host ?: stringResource(R.string.github_proxy_address_automatic))
        },
        trailingContent = { SettingChevron() },
        onClick = { editing = true }
    )
    if (editing) {
        GitHubProxyAddressDialog(
            current = address,
            onDismiss = { editing = false },
            onSave = {
                editing = false
                onAddressChange(it)
            }
        )
    }
}

@Composable
internal fun GitHubProxyAddressDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val saved = GitHubProxy.parse(current)?.prefix?.toString()
    var custom by rememberSaveable { mutableStateOf(saved != null) }
    var address by rememberSaveable { mutableStateOf(saved.orEmpty()) }
    val entered = if (custom) GitHubProxy.parse(address)?.prefix?.toString() else ""
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.settings_app_update_github_proxy_address)) },
        text = {
            ScrollableDialogColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MiuixSettingsChoiceRow(
                    title = stringResource(R.string.github_proxy_address_automatic),
                    subtitle = GitHubProxy.builtIn.hostNames(),
                    selected = !custom,
                    onClick = { custom = false }
                )
                MiuixSettingsChoiceRow(
                    title = stringResource(R.string.github_proxy_address_custom),
                    selected = custom,
                    onClick = { custom = true }
                )
                if (custom) {
                    MiuixSettingsTextField(
                        value = address,
                        onValueChange = { address = it },
                        singleLine = true,
                        placeholder = { Text("https://") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done)
                    )
                    Text(
                        stringResource(R.string.github_proxy_address_hint, GitHubProxy.builtIn.first().prefix.toString()),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(
                onClick = { entered?.let(onSave) },
                enabled = entered != null,
                text = { Text(stringResource(CoreCommonR.string.action_confirm)) }
            )
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = onDismiss, text = { Text(stringResource(CoreCommonR.string.action_cancel)) })
        }
    )
}
