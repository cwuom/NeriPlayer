package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.update.AppUpdateManager
import moe.ouom.neriplayer.core.update.isBlockedFromGitHub
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import moe.ouom.neriplayer.ui.bigscreen.component.BigForm
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.update.GitHubBlockedEffect
import moe.ouom.neriplayer.ui.screen.tab.settings.update.gitHubProxyConsentTexts
import moe.ouom.neriplayer.ui.screen.tab.settings.update.hostNames
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 开启前先说明代理由第三方提供；检查或下载到不了 GitHub 时也用同一个面板提议 */
@Composable
internal fun BigGitHubProxyRows() {
    val screen = LocalBigScreen.current
    val manager = remember(screen.context) { AppUpdateManager.get(screen.context.applicationContext) }
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val setting = AutoSettingsSchema.appUpdate.gitHubProxyEnabled
    val enabled by remember(repository) { repository.flow(setting) }.collectAsStateWithLifecycle(initialValue = null)
    val address by remember(repository) { repository.flow(AutoSettingsSchema.appUpdate.gitHubProxyAddress) }
        .collectAsStateWithLifecycle(initialValue = "")
    val title = stringResource(setting.titleRes)
    val explanation = gitHubProxyConsentTexts(address).joinToString("\n\n")
    val confirm = stringResource(AppR.string.github_proxy_consent_confirm)
    // 只有提议时才接着重做失败的那一步；自己来开关的人不一定要马上下载
    val ask = { retries: Boolean ->
        screen.panels.show(title) {
            BigConfirm(explanation, confirm, screen.panels, Icons.Rounded.Hub) {
                scope.launch {
                    repository.set(setting, true)
                    if (retries && manager.state.value.isBlockedFromGitHub) manager.retryFailed()
                }
            }
        }
    }
    GitHubBlockedEffect(manager.state, enabled) {
        if (manager.claimProxyOffer()) {
            ask(true)
            scope.launch { manager.onProxyOfferShown() }
        }
    }
    BigOptionRow(
        title = title,
        summary = stringResource(setting.descriptionRes),
        switched = enabled == true,
        focusKey = setting.key,
        onClick = { if (enabled == true) scope.launch { repository.set(setting, false) } else ask(false) }
    )
    if (enabled == true) BigGitHubProxyAddressRow(address) {
        scope.launch { repository.set(AutoSettingsSchema.appUpdate.gitHubProxyAddress, it) }
    }
}

/** 内置的代理也不通时，可以换成自己的 */
@Composable
private fun BigGitHubProxyAddressRow(address: String, onSave: (String) -> Unit) {
    val screen = LocalBigScreen.current
    val setting = AutoSettingsSchema.appUpdate.gitHubProxyAddress
    val title = stringResource(setting.titleRes)
    val custom = GitHubProxy.parse(address)
    val automatic = stringResource(AppR.string.github_proxy_address_automatic)
    val options = listOf(
        BigChoice(false, automatic, GitHubProxy.builtIn.hostNames()),
        BigChoice(true, stringResource(AppR.string.github_proxy_address_custom), custom?.host)
    )
    fun save(value: String) {
        screen.panels.close()
        onSave(value)
    }
    BigOptionRow(
        title = title,
        value = custom?.host ?: automatic,
        focusKey = setting.key,
        onClick = {
            screen.panels.show(title) {
                BigChoiceList(options, custom != null) { usesCustom ->
                    if (!usesCustom) save("")
                    else screen.panels.show(title) { BigGitHubProxyAddressForm(custom?.prefix?.toString().orEmpty(), onSave = ::save) }
                }
            }
        }
    )
}

@Composable
internal fun BigGitHubProxyAddressForm(current: String, onSave: (String) -> Unit) {
    var invalid by remember { mutableStateOf(false) }
    val example = GitHubProxy.builtIn.first().prefix.toString()
    BigForm(
        fields = remember(current) {
            listOf(BigFormField(Address, CoreCommonR.string.settings_app_update_github_proxy_address, current, KeyboardType.Uri, hint = example))
        },
        submitLabel = stringResource(CoreCommonR.string.action_confirm),
        message = if (invalid) stringResource(AppR.string.github_proxy_address_hint, example) else null
    ) { values ->
        val proxy = GitHubProxy.parse(values.getValue(Address))
        invalid = proxy == null
        if (proxy != null) onSave(proxy.prefix.toString())
    }
}

private const val Address = "address"
