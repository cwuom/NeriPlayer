package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsAccountCardSurface
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.viewmodel.mod.ModLoginViewModel

internal fun modLoginSources(mods: List<InstalledMod>): List<InstalledMod> = mods.filter {
    it.running && it.isGranted(ModPermission.Account) && it.contributions.source?.login != null
}

/** 第三方平台登录页里，每个支持登录的模组音源占一张卡片 */
@Composable
internal fun ModAccountCards() {
    val mods by AppContainer.mods.manager.mods.collectAsStateWithLifecycle()
    val sources = remember(mods) { modLoginSources(mods) }
    var loginId by rememberSaveable { mutableStateOf<String?>(null) }
    OriginalAppText {
        sources.forEach { mod ->
            SettingsAccountCardSurface {
                ModAccountRow(mod, { ModAvatar(mod.id, mod.contributions.source?.name.orEmpty(), 44.dp) }, onLogin = { loginId = mod.id })
            }
        }
        sources.firstOrNull { it.id == loginId }?.let { ModLoginDialog(it) { loginId = null } }
    }
}

@Composable
internal fun ModAccountRow(
    mod: InstalledMod, leading: @Composable () -> Unit, onLogin: () -> Unit,
    vm: ModLoginViewModel = viewModel { ModLoginViewModel() }
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val account = mod.accountName
    val allowed = mod.isGranted(ModPermission.Account)
    ModRow(
        title = mod.contributions.source?.name ?: mod.manifest.name,
        description = when {
            !allowed -> stringResource(CoreCommonR.string.mod_account_not_allowed)
            account == null -> stringResource(CoreCommonR.string.mod_account_provided_by, mod.manifest.name)
            else -> stringResource(CoreCommonR.string.mod_account_signed_in, account)
        },
        leading = leading
    ) {
        if (account == null) MiuixSettingsButton(onClick = onLogin, enabled = allowed) {
            Text(stringResource(CoreCommonR.string.mod_login))
        } else MiuixSettingsOutlinedButton(onClick = { vm.logout(mod.id) { AppFeedback.show(context, it.resolve(resources)) } }) {
            Text(stringResource(CoreCommonR.string.mod_logout))
        }
    }
}

@Composable
internal fun ModLoginDialog(
    mod: InstalledMod, vm: ModLoginViewModel = viewModel { ModLoginViewModel() }, onDismiss: () -> Unit
) {
    val login = mod.contributions.source?.login ?: return
    val state by vm.state.collectAsStateWithLifecycle()
    // 只放在内存里，旋转屏幕后需要重新输入，密码不会写进系统保存的页面状态
    val values = remember(mod.id) { mutableStateMapOf<String, String>() }
    val close = {
        vm.reset()
        onDismiss()
    }
    MiuixSettingsDialog(
        onDismissRequest = { if (!state.busy) close() },
        title = { Text(stringResource(CoreCommonR.string.mod_login_title, mod.contributions.source?.name.orEmpty())) },
        text = {
            MiuixSettingsDialogContent {
                Text(stringResource(CoreCommonR.string.mod_login_notice, mod.manifest.name), color = MaterialTheme.colorScheme.error)
                if (login.hint.isNotBlank()) Text(login.hint)
                login.fields.forEach { field ->
                    ModLoginInput(field, values[field.key].orEmpty(), !state.busy) { values[field.key] = it }
                }
                state.error?.let { MiuixSettingsInlineMessage(it.asString(), isSuccess = false) }
            }
        },
        confirmButton = {
            MiuixSettingsButton(onClick = { vm.login(mod, values.toMap(), close) }, enabled = !state.busy) {
                Text(stringResource(if (state.busy) CoreCommonR.string.mod_login_busy else CoreCommonR.string.mod_login))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = close, enabled = !state.busy) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}

@Composable
private fun ModLoginInput(field: ModLoginField, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    val password = field.type == ModLoginField.TYPE_PASSWORD
    val keyboard = when (field.type) {
        ModLoginField.TYPE_PASSWORD -> KeyboardType.Password
        ModLoginField.TYPE_SERVER -> KeyboardType.Uri
        else -> KeyboardType.Text
    }
    MiuixSettingsTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        label = { Text(field.title) },
        placeholder = if (field.placeholder.isBlank()) null else ({ Text(field.placeholder) }),
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None
    )
}
