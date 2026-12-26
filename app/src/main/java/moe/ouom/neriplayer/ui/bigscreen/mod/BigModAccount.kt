package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.bigscreen.component.BigBackHandler
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigForm
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigSteps
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut
import moe.ouom.neriplayer.ui.screen.mod.account.ModLoginWay
import moe.ouom.neriplayer.ui.screen.mod.account.ModQrPane
import moe.ouom.neriplayer.ui.screen.mod.account.ModSyncLook
import moe.ouom.neriplayer.ui.screen.mod.account.accountText
import moe.ouom.neriplayer.ui.screen.mod.account.canRenewCode
import moe.ouom.neriplayer.ui.screen.mod.account.modLoginWays
import moe.ouom.neriplayer.ui.screen.mod.account.modSyncs
import moe.ouom.neriplayer.ui.screen.mod.account.rememberLogout
import moe.ouom.neriplayer.ui.screen.mod.account.rememberWebLogin
import moe.ouom.neriplayer.ui.viewmodel.mod.ModLoginViewModel

/** 模组音源的账号：登录、退出，和要不要把收藏、听过的歌告诉平台 */
@Composable
internal fun BigModAccount(mod: InstalledMod, steps: BigSteps) {
    if (mod.contributions.source?.login != null) BigModSignIn(mod, steps)
    // 不用登录的音源也可以收下喜欢的歌和听过的歌
    modSyncs(mod).forEach { sync ->
        val look = ModSyncLook.of(sync)
        val on = sync.chosenIn(mod)
        BigOptionRow(
            stringResource(look.title), summary = stringResource(look.about), icon = look.icon, switched = on,
            onClick = { AppContainer.mods.manager.setSynced(mod.id, sync, !on) }
        )
    }
}

@Composable
private fun BigModSignIn(mod: InstalledMod, steps: BigSteps) {
    val vm: ModLoginViewModel = viewModel { ModLoginViewModel() }
    val logout = rememberLogout(mod, vm)
    val allowed = mod.isGranted(ModPermission.Account)
    BigOptionRow(
        title = stringResource(if (mod.accountName == null) CoreCommonR.string.mod_login else CoreCommonR.string.mod_login_again),
        summary = accountText(mod, allowed), icon = Icons.Rounded.AccountCircle, enabled = allowed && mod.running,
        modifier = steps.mark("login"), onClick = { steps.open("login") { BigModLogin(mod, vm, steps::back) } }
    )
    if (mod.accountName != null) BigOptionRow(stringResource(CoreCommonR.string.mod_logout), icon = Icons.AutoMirrored.Rounded.Logout, onClick = logout)
}

/** 电视旁边就有手机，扫码最方便，排在第一个 */
internal fun bigModLoginWays(login: ModLoginSpec): List<ModLoginWay> = modLoginWays(login).sortedBy { it != ModLoginWay.Code }

private val ModLoginWay.icon: ImageVector
    get() = when (this) {
        ModLoginWay.Web -> Icons.Rounded.Public
        ModLoginWay.Form -> Icons.Rounded.Edit
        ModLoginWay.Code -> Icons.Rounded.QrCode2
    }

@Composable
private fun BigModLogin(mod: InstalledMod, vm: ModLoginViewModel, onDone: () -> Unit) {
    val login = mod.contributions.source?.login ?: return
    val ways = remember(login) { bigModLoginWays(login) }
    // 只有一种办法时直接进去；网页要先看说明再打开
    val only = ways.singleOrNull()?.takeIf { it != ModLoginWay.Web }
    var chosen by remember { mutableStateOf(only) }
    val leaveWay = {
        vm.reset()
        chosen = null
    }
    BigBackHandler(enabled = chosen != null && only == null, onBack = leaveWay)
    val latest by vm.state.collectAsStateWithLifecycle()
    val state = latest.takeIf { it.modId == mod.id } ?: ModLoginViewModel.State()
    DisposableEffect(vm) { onDispose { vm.reset() } }
    if (state.done) LaunchedEffect(Unit) { onDone() }
    val openWeb = rememberWebLogin(mod, login.web, vm)
    when (chosen) {
        ModLoginWay.Form -> BigModLoginForm(mod, login, state, vm)
        ModLoginWay.Code -> BigModLoginCode(mod, state, vm, onBack = if (only == null) leaveWay else onDone)
        else -> BigStepColumn {
            BigModNote(stringResource(CoreCommonR.string.mod_login_notice_session, mod.manifest.name), warning = true)
            if (login.hint.isNotBlank()) BigModNote(login.hint)
            ways.forEach { way ->
                BigOptionRow(stringResource(way.title), icon = way.icon, enabled = !state.busy, onClick = { if (way == ModLoginWay.Web) openWeb() else chosen = way })
            }
            BigModLoginError(state)
        }
    }
}

@Composable
private fun BigModLoginError(state: ModLoginViewModel.State) {
    val error = state.error ?: return
    BigModNote(error.resolve(LocalResources.current), warning = true)
}

@Composable
private fun BigModLoginForm(mod: InstalledMod, login: ModLoginSpec, state: ModLoginViewModel.State, vm: ModLoginViewModel) = BigForm(
    fields = remember(login) { login.fields.map(::bigModLoginField) },
    submitLabel = stringResource(CoreCommonR.string.mod_login),
    message = state.error?.resolve(LocalResources.current),
    busy = state.busy,
    intro = listOf(stringResource(CoreCommonR.string.mod_login_notice, mod.manifest.name), login.hint).filter(String::isNotBlank).joinToString("\n")
) { vm.login(mod, it) }

internal fun bigModLoginField(field: ModLoginField) = BigFormField(
    key = field.key, label = field.title, hint = field.placeholder, required = false,
    type = when (field.type) {
        ModLoginField.TYPE_PASSWORD -> KeyboardType.Password
        ModLoginField.TYPE_SERVER -> KeyboardType.Uri
        else -> KeyboardType.Text
    }
)

@Composable
private fun BigModLoginCode(mod: InstalledMod, state: ModLoginViewModel.State, vm: ModLoginViewModel, onBack: () -> Unit) {
    val button = remember { FocusRequester() }
    LaunchedEffect(mod.id) { vm.showCode(mod.id) }
    LaunchedEffect(Unit) { button.requestWhenLaidOut() }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ModQrPane(state)
        BigModNote(stringResource(CoreCommonR.string.mod_login_notice_session, mod.manifest.name), warning = true)
        BigModLoginError(state)
        // 同一个按钮，过期以后换成重新取，焦点不用搬
        val renew = state.canRenewCode
        BigButton(
            stringResource(if (renew) CoreCommonR.string.mod_login_qr_renew else CoreCommonR.string.action_back),
            onClick = { if (renew) vm.showCode(mod.id) else onBack() }, modifier = Modifier.focusRequester(button)
        )
    }
}
