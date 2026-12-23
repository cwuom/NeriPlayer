package moe.ouom.neriplayer.ui.screen.mod.account

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.SettingsAccountCardSurface
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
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
            // 每一行自己带着边距，加起来和别的账号卡片一样是 20
            SettingsAccountCardSurface(padding = PaddingValues(horizontal = 4.dp, vertical = 10.dp)) {
                Column {
                    ModAccountRow(
                        mod, { ModAvatar(mod.id, mod.contributions.source?.name.orEmpty(), AvatarSize) }, onLogin = { loginId = mod.id },
                        titleStyle = MaterialTheme.typography.titleMedium
                    )
                    ModSyncRows(mod, Modifier.width(AvatarSize))
                }
            }
        }
        sources.firstOrNull { it.id == loginId }?.let { ModLoginDialog(it) { loginId = null } }
    }
}

@Composable
internal fun ModAccountRow(
    mod: InstalledMod, leading: @Composable () -> Unit, onLogin: () -> Unit,
    vm: ModLoginViewModel = viewModel { ModLoginViewModel() }, titleStyle: TextStyle = MaterialTheme.typography.bodyLarge
) {
    val allowed = mod.isGranted(ModPermission.Account)
    val logout = rememberLogout(mod, vm)
    ModRow(
        title = mod.contributions.source?.name ?: mod.manifest.name, description = accountText(mod, allowed),
        warning = allowed && mod.accountExpired, titleStyle = titleStyle, leading = { ModAccountAvatar(mod, leading) },
        below = { if (mod.accountName != null) ModAccountFacts(mod.accountCard) }
    ) {
        // 过期的账号先提供重新登录，要退出可以在登录窗口里退
        if (mod.accountName == null || mod.accountExpired) MiuixSettingsButton(onClick = onLogin, enabled = allowed && mod.running) {
            Text(stringResource(if (mod.accountExpired) CoreCommonR.string.mod_login_again else CoreCommonR.string.mod_login))
        } else MiuixSettingsOutlinedButton(onClick = logout) { Text(stringResource(CoreCommonR.string.mod_logout)) }
    }
}

@Composable
internal fun rememberLogout(mod: InstalledMod, vm: ModLoginViewModel): () -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    return { vm.logout(mod.id) { AppFeedback.show(context, it.resolve(resources)) } }
}

@Composable
private fun accountText(mod: InstalledMod, allowed: Boolean): String {
    val account = mod.accountName
    return when {
        !allowed -> stringResource(CoreCommonR.string.mod_account_not_allowed)
        account == null -> stringResource(CoreCommonR.string.mod_account_provided_by, mod.manifest.name)
        mod.accountExpired -> stringResource(CoreCommonR.string.mod_account_expired, account)
        else -> stringResource(CoreCommonR.string.mod_account_signed_in, account)
    }
}

private val AvatarSize = 44.dp
