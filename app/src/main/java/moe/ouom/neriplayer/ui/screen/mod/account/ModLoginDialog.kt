package moe.ouom.neriplayer.ui.screen.mod.account

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.UUID
import moe.ouom.neriplayer.activity.auth.mod.ModWebLoginContract
import moe.ouom.neriplayer.activity.auth.mod.ModWebLoginPage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModWebLogin
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.component.common.NeriSegmentedTabs
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.ui.viewmodel.mod.ModLoginViewModel

internal enum class ModLoginWay(val title: Int) {
    Web(CoreCommonR.string.mod_login_way_web), Form(CoreCommonR.string.mod_login_way_form), Code(CoreCommonR.string.mod_login_way_qr)
}

/** 一台手机扫不了自己屏幕上的码，所以扫码排在最后 */
internal fun modLoginWays(login: ModLoginSpec): List<ModLoginWay> = ModLoginWay.entries.filter {
    when (it) {
        ModLoginWay.Web -> login.web != null
        ModLoginWay.Form -> login.form
        ModLoginWay.Code -> login.qr
    }
}

@Composable
internal fun ModLoginDialog(
    mod: InstalledMod, vm: ModLoginViewModel = viewModel { ModLoginViewModel() }, onDismiss: () -> Unit
) = OriginalAppText {
    val login = mod.contributions.source?.login ?: return@OriginalAppText
    val ways = remember(login) { modLoginWays(login) }
    var chosen by rememberSaveable(mod.id) { mutableStateOf<ModLoginWay?>(null) }
    val way = chosen?.takeIf(ways::contains) ?: ways.firstOrNull() ?: return@OriginalAppText
    val latest by vm.state.collectAsStateWithLifecycle()
    val state = latest.takeIf { it.modId == mod.id } ?: ModLoginViewModel.State()
    // 只放在内存里，旋转屏幕后需要重新输入，密码不会写进系统保存的页面状态
    val values = remember(mod.id) { mutableStateMapOf<String, String>() }
    val close = {
        vm.reset()
        onDismiss()
    }
    val openWeb = rememberWebLogin(mod, login.web, vm)
    val logout = rememberLogout(mod, vm)
    if (state.done) LaunchedEffect(mod.id) { close() }
    if (way == ModLoginWay.Code) LaunchedEffect(mod.id) {
        if (vm.state.value.let { it.modId != mod.id || it.code == null }) vm.showCode(mod.id)
    }
    val submitting = state.busy && way != ModLoginWay.Code
    MiuixSettingsDialog(
        onDismissRequest = { if (!submitting) close() },
        title = { Text(stringResource(CoreCommonR.string.mod_login_title, mod.contributions.source?.name.orEmpty())) },
        text = {
            MiuixSettingsDialogContent {
                if (ways.size > 1) NeriSegmentedTabs(ways.map { stringResource(it.title) }, ways.indexOf(way), onSelected = {
                    vm.reset()
                    chosen = ways[it]
                })
                ModLoginNotice(way, mod.manifest.name)
                if (login.hint.isNotBlank()) Text(login.hint)
                when (way) {
                    ModLoginWay.Web -> ModWebLoginHint(login.web)
                    ModLoginWay.Form -> login.fields.forEach { field ->
                        ModLoginInput(field, values[field.key].orEmpty(), !submitting) { values[field.key] = it }
                    }
                    ModLoginWay.Code -> ModQrPane(state)
                }
                state.error?.let { MiuixSettingsInlineMessage(it.asString(), isSuccess = false) }
            }
        },
        confirmButton = {
            ModLoginConfirm(way, state) {
                when (way) {
                    ModLoginWay.Web -> openWeb()
                    // 没填的也要交出去，脚本里读到的才是空字符串
                    ModLoginWay.Form -> vm.login(mod, login.fields.associate { it.key to values[it.key].orEmpty() })
                    ModLoginWay.Code -> vm.showCode(mod.id)
                }
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = close, enabled = !submitting) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        },
        // 过期了的在这里除了重新登录，也可以干脆退出
        neutralButton = if (!mod.accountExpired) null else ({
            MiuixSettingsTextButton(enabled = !submitting, onClick = {
                logout()
                close()
            }) { Text(stringResource(CoreCommonR.string.mod_logout)) }
        })
    )
}

/**
 * 打开登录网页的动作。页面开着时应用可能被系统回收，所以结果靠系统转交，不靠这里等
 *
 * 系统转交的结果可能来得很晚，只收最后打开的那一次的；期间账号变了，那一次也不算了
 */
@Composable
internal fun rememberWebLogin(mod: InstalledMod, web: ModWebLogin?, vm: ModLoginViewModel): () -> Unit {
    var attempt by rememberSaveable(mod.id, mod.accountName) { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ModWebLoginContract()) { answer ->
        if (answer != null && answer.attempt == attempt) {
            attempt = null
            vm.finishWeb(mod.id, answer)
        }
    }
    return {
        val fresh = UUID.randomUUID().toString()
        val page = web?.let { ModWebLoginPage.of(mod, it, fresh) }
        if (page == null) vm.fail(mod.id, feedbackText(CoreCommonR.string.mod_login_web_not_allowed)) else {
            attempt = fresh
            launcher.launch(page)
        }
    }
}

@Composable
private fun ModLoginNotice(way: ModLoginWay, modName: String) = Text(
    stringResource(
        if (way == ModLoginWay.Form) CoreCommonR.string.mod_login_notice else CoreCommonR.string.mod_login_notice_session, modName
    ),
    color = MaterialTheme.colorScheme.error
)

@Composable
private fun ModWebLoginHint(web: ModWebLogin?) {
    val byHand = web?.done.isNullOrEmpty()
    Text(stringResource(if (byHand) CoreCommonR.string.mod_login_web_by_hand else CoreCommonR.string.mod_login_web_automatic))
}

/** 二维码还有效时不需要再点什么 */
@Composable
private fun ModLoginConfirm(way: ModLoginWay, state: ModLoginViewModel.State, onClick: () -> Unit) {
    if (way == ModLoginWay.Code && !state.canRenewCode) return
    MiuixSettingsButton(onClick = onClick, enabled = !state.busy) {
        Text(stringResource(when {
            way == ModLoginWay.Code -> CoreCommonR.string.mod_login_qr_renew
            state.busy -> CoreCommonR.string.mod_login_busy
            way == ModLoginWay.Web -> CoreCommonR.string.mod_login_web_open
            else -> CoreCommonR.string.mod_login
        }))
    }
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
