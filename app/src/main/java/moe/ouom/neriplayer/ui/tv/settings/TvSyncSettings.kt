package moe.ouom.neriplayer.ui.tv.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.settings.dialog.isWebDavCleartextUrl
import moe.ouom.neriplayer.ui.screen.tab.settings.state.formatSyncTime
import moe.ouom.neriplayer.ui.sync.upgrade.rememberSyncProtocolUpgradeViewModel
import moe.ouom.neriplayer.ui.tv.component.TvForm
import moe.ouom.neriplayer.ui.tv.component.TvFormField
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.rememberTvFormValues
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.viewmodel.WebDavSyncUiState
import moe.ouom.neriplayer.ui.viewmodel.WebDavSyncViewModel

private const val Server = "server"
private const val User = "user"
private const val Password = "password"
private const val Folder = "folder"

/** 电视和车机只做 WebDAV 同步，填一次地址就行；GitHub 和文件备份在手机界面里 */
@Composable
internal fun TvSyncRows() {
    val tv = LocalTv.current
    val vm: WebDavSyncViewModel = viewModel()
    val upgrade = rememberSyncProtocolUpgradeViewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    LaunchedEffect(vm) { withContext(Dispatchers.IO) { vm.initialize(tv.context.applicationContext) } }
    LaunchedEffect(ui.successMessage, ui.errorMessage) {
        val message = ui.successMessage ?: ui.errorMessage ?: return@LaunchedEffect
        // 填表时的错误留在表格里显示
        if (tv.panels.content != null && ui.errorMessage != null) return@LaunchedEffect
        tv.tell(message.resolve(resources))
        vm.clearMessages()
    }
    val title = stringResource(CoreCommonR.string.webdav_sync_title)
    TvOptionRow(
        title = title,
        summary = if (ui.isConfigured) ui.serverUrl else stringResource(CoreCommonR.string.webdav_sync_desc),
        value = stringResource(if (ui.isConfigured) CoreCommonR.string.settings_configured else CoreCommonR.string.settings_not_configured),
        focusKey = "webdav",
        onClick = {
            vm.clearMessages()
            tv.panels.show(title) { TvWebDavForm(vm) }
        }
    )
    if (!ui.isConfigured) return
    fun sync() {
        vm.performSync(tv.context) { challenge -> upgrade.requestUpgrade(challenge) { sync() } }
    }
    TvOptionRow(
        title = stringResource(CoreCommonR.string.sync_now),
        summary = lastSyncLabel(ui),
        enabled = !ui.isSyncing,
        focusKey = "sync_now",
        onClick = ::sync
    )
    TvSwitchRow(
        stringResource(CoreCommonR.string.sync_auto), ui.autoSyncEnabled, focusKey = "sync_auto",
        summary = stringResource(CoreCommonR.string.webdav_auto_sync_desc)
    ) { vm.toggleAutoSync(tv.context, it) }
    val clear = stringResource(CoreCommonR.string.settings_clear_config)
    TvOptionRow(title = clear, focusKey = "sync_clear", onClick = {
        tv.panels.show(clear) {
            TvConfirm(stringResource(CoreCommonR.string.webdav_clear_config_desc), clear, tv.panels, Icons.Rounded.Delete) {
                vm.clearConfiguration(tv.context)
            }
        }
    })
}

@Composable
private fun lastSyncLabel(ui: WebDavSyncUiState): String =
    if (ui.lastSyncTime <= 0L) stringResource(CoreCommonR.string.sync_not_synced)
    else stringResource(CoreCommonR.string.sync_last_time, formatSyncTime(ui.lastSyncTime))

@Composable
private fun ColumnScope.TvWebDavForm(vm: WebDavSyncViewModel) {
    val tv = LocalTv.current
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    var submitted by remember { mutableStateOf(false) }
    LaunchedEffect(ui.isValidating, ui.successMessage) {
        if (submitted && !ui.isValidating && ui.successMessage != null) tv.panels.close()
    }
    fun save(values: Map<String, String>) {
        submitted = true
        vm.validateAndSaveConfiguration(
            tv.context, values.getValue(Server), values.getValue(User), values.getValue(Password), values.getValue(Folder)
        )
    }
    val fields = remember {
        listOf(
            TvFormField(Server, CoreCommonR.string.webdav_server_url_label, ui.serverUrl, KeyboardType.Uri, hint = "https://example.com/dav"),
            TvFormField(User, CoreCommonR.string.webdav_username_label, ui.username, KeyboardType.Email),
            TvFormField(Password, CoreCommonR.string.webdav_password_label, type = KeyboardType.Password),
            TvFormField(Folder, CoreCommonR.string.webdav_base_path_label, ui.basePath, KeyboardType.Uri, hint = "backup/neriplayer", required = false)
        )
    }
    // 确认不加密的地址时表单会先收起来，填好的内容要留着
    val draft = rememberTvFormValues(fields)
    var unsafe by remember { mutableStateOf<Map<String, String>?>(null) }
    unsafe?.let { values ->
        // 不加密的地址会明文发送密码，和手机上一样先问一声
        return TvConfirm(
            stringResource(AppR.string.webdav_cleartext_confirm_message), stringResource(AppR.string.webdav_cleartext_confirm),
            onCancel = { unsafe = null }, icon = Icons.Rounded.Check
        ) {
            unsafe = null
            save(values)
        }
    }
    TvForm(
        fields = fields,
        values = draft,
        submitLabel = stringResource(CoreCommonR.string.webdav_validate_and_save),
        busy = ui.isValidating,
        message = ui.errorMessage?.resolve(resources)
    ) { values -> if (isWebDavCleartextUrl(values.getValue(Server))) unsafe = values else save(values) }
}
