package moe.ouom.neriplayer.ui.screen.mod.server

import android.content.ClipData
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.manifest.ModServerSpec
import moe.ouom.neriplayer.mod.server.ModServerAddress
import moe.ouom.neriplayer.mod.server.ModServerProblem
import moe.ouom.neriplayer.mod.server.ModServerStatus
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.account.qrBitmap
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 模组开放的端口：开没开、谁能访问、从哪里打开 */
@Composable
internal fun ModServerCard(mod: InstalledMod, spec: ModServerSpec) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val servers = AppContainer.mods.manager.servers
    val states by servers.states.collectAsStateWithLifecycle()
    val status = states[mod.id]
    // 换过密钥，或者离开应用时换了网络，地址都要重新取
    var visits by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visits++
        onPauseOrDispose {}
    }
    val address by produceState<ModServerAddress?>(null, status, visits) { value = servers.address(mod.id) }
    val copied = stringResource(CoreCommonR.string.mod_server_copied)
    val renewed = stringResource(CoreCommonR.string.mod_server_renewed)
    ModServerContent(
        spec, status, address, onRetry = { scope.launch { servers.retry() } },
        onCopy = {
            copyAddress(context, it)
            if (!spec.open) AppFeedback.show(context, copied)
        },
        onRenew = {
            AppContainer.mods.renewServerKey(mod.id) {
                visits++
                AppFeedback.show(context, renewed)
            }
        }
    )
}

@Composable
internal fun ModServerContent(
    spec: ModServerSpec, status: ModServerStatus?, address: ModServerAddress?, onRetry: () -> Unit, onCopy: (String) -> Unit, onRenew: () -> Unit
) {
    val problem = status?.problem
    ModRow(
        stringResource(CoreCommonR.string.mod_server_title, spec.port), description = stringResource(serverText(status)),
        warning = problem != null, leading = { ModIconTile(Icons.Outlined.Dns, warning = problem != null) }
    ) {
        if (problem == ModServerProblem.InUse || problem == ModServerProblem.Failed) MiuixSettingsOutlinedButton(onClick = onRetry) {
            Text(stringResource(CoreCommonR.string.mod_server_retry))
        }
    }
    if (status == null || problem != null) return
    if (spec.open) Notice(CoreCommonR.string.mod_server_no_key)
    AddressRow(CoreCommonR.string.mod_server_address_local, address?.local, "", { ModIconTile(Icons.Outlined.Smartphone) }, onCopy)
    if (status.lan) {
        val missing = if (address == null) "" else stringResource(CoreCommonR.string.mod_server_no_network)
        AddressRow(CoreCommonR.string.mod_server_address_lan, address?.lan, missing, { ModIconTile(Icons.Outlined.Lan) }, onCopy, withCode = true)
    } else if (spec.lan) Notice(CoreCommonR.string.mod_server_lan_wanted)
    if (!spec.open) ModRow(
        stringResource(CoreCommonR.string.mod_server_renew), description = stringResource(CoreCommonR.string.mod_server_renew_desc),
        leading = { ModIconTile(Icons.Outlined.Key) }, onClick = onRenew
    )
}

internal fun serverText(status: ModServerStatus?): Int = when (status?.problem) {
    null -> when {
        status == null -> CoreCommonR.string.mod_server_off
        status.lan -> CoreCommonR.string.mod_server_lan
        else -> CoreCommonR.string.mod_server_device
    }
    ModServerProblem.Invalid -> CoreCommonR.string.mod_server_invalid
    ModServerProblem.Reserved -> CoreCommonR.string.mod_server_reserved
    ModServerProblem.InUse -> CoreCommonR.string.mod_server_in_use
    ModServerProblem.Failed -> CoreCommonR.string.mod_server_failed
}

@Composable
private fun Notice(text: Int) = MiuixSettingsInlineMessage(
    stringResource(text), isSuccess = false, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
)

/** 屏幕可能正在被截图，显示的地址不带密钥，复制和扫码得到的才带 */
@Composable
private fun AddressRow(
    title: Int, address: String?, missing: String, leading: @Composable () -> Unit, onCopy: (String) -> Unit, withCode: Boolean = false
) {
    var code by remember { mutableStateOf(false) }
    ModRow(
        stringResource(title), description = address?.substringBefore('?') ?: missing, leading = leading,
        below = {
            if (address != null && withCode) MiuixSettingsTextButton(onClick = { code = !code }) {
                Text(stringResource(if (code) CoreCommonR.string.mod_server_code_hide else CoreCommonR.string.mod_server_code))
            }
            if (address != null && code) AddressCode(address)
        }
    ) {
        if (address != null) MiuixSettingsOutlinedButton(onClick = { onCopy(address) }) { Text(stringResource(CoreCommonR.string.mod_server_copy)) }
    }
}

/** 画在白底上，深色主题下也扫得出来 */
@Composable
private fun AddressCode(address: String) = Image(
    remember(address) { qrBitmap(address) }.asImageBitmap(), stringResource(CoreCommonR.string.mod_server_code),
    Modifier.size(176.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(8.dp),
    filterQuality = FilterQuality.None
)

/** 标成敏感内容，系统的剪贴板预览里不会显示密钥 */
private fun copyAddress(context: Context, address: String) {
    val clip = ClipData.newPlainText(context.getString(CoreCommonR.string.mod_permission_server), address)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
}
