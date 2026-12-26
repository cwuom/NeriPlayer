package moe.ouom.neriplayer.ui.tv.settings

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
import moe.ouom.neriplayer.data.sync.host.SyncProtocolUpgradeRepository
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.tab.settings.dialog.isWebDavCleartextUrl
import moe.ouom.neriplayer.ui.screen.tab.settings.state.formatSyncTime
import moe.ouom.neriplayer.ui.sync.upgrade.SyncProtocolUpgradeViewModel
import moe.ouom.neriplayer.ui.sync.upgrade.rememberSyncProtocolUpgradeViewModel
import moe.ouom.neriplayer.ui.tv.component.TvButton
import moe.ouom.neriplayer.ui.tv.component.TvForm
import moe.ouom.neriplayer.ui.tv.component.TvFormField
import moe.ouom.neriplayer.ui.tv.component.TvNotice
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.rememberTvFormValues
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.viewmodel.WebDavSyncViewModel

private const val Server = "server"
private const val User = "user"
private const val Password = "password"
private const val Folder = "folder"

/** GitHub 和 WebDAV 两种同步，可以只用一种；文件备份在手机界面里 */
@Composable
internal fun TvSyncRows() {
    val upgrade = rememberSyncProtocolUpgradeViewModel()
    TvGitHubSyncRows(upgrade)
    TvWebDavSyncRows(upgrade)
    TvPlatformSyncRows()
}

@Composable
private fun TvWebDavSyncRows(upgrade: SyncProtocolUpgradeViewModel) {
    val tv = LocalTv.current
    val vm: WebDavSyncViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { withContext(Dispatchers.IO) { vm.initialize(tv.context.applicationContext) } }
    TvSyncMessages(ui.successMessage, ui.errorMessage, vm::clearMessages)
    val title = stringResource(CoreCommonR.string.webdav_sync_title)
    TvOptionRow(
        title = title,
        summary = if (ui.isConfigured) ui.serverUrl else stringResource(CoreCommonR.string.webdav_sync_desc),
        value = configuredLabel(ui.isConfigured),
        focusKey = "webdav",
        onClick = {
            vm.clearMessages()
            tv.panels.show(title) { TvSyncReady(upgrade) { TvWebDavForm(vm) } }
        }
    )
    if (!ui.isConfigured) return
    fun sync(target: String) {
        vm.performSyncForTarget(tv.context, target, onFinished = upgrade::refreshTargets) { challenge ->
            upgrade.requestUpgrade(challenge) { sync(challenge.targetId) }
        }
    }
    TvSyncActions(
        key = "webdav", syncing = ui.isSyncing, lastSync = ui.lastSyncTime, onSync = { sync(SyncProtocolUpgradeRepository.webDavTargetHash(ui.serverUrl, ui.basePath, ui.username)) },
        auto = ui.autoSyncEnabled, autoSummary = stringResource(CoreCommonR.string.webdav_auto_sync_desc),
        onAuto = { vm.toggleAutoSync(tv.context, it) },
        clearMessage = stringResource(CoreCommonR.string.webdav_clear_config_desc),
        onClear = { vm.clearConfiguration(tv.context) }
    )
}

/** 应用刚打开时要先核对已有备份的版本，核对完才能改同步配置，和手机上一样 */
@Composable
internal fun TvSyncReady(upgrade: SyncProtocolUpgradeViewModel, form: @Composable () -> Unit) {
    val state by upgrade.uiState.collectAsStateWithLifecycle()
    when {
        state.startupRegistrationComplete -> form()
        state.hasError -> TvNotice(
            title = stringResource(state.errorDetail?.messageRes ?: CoreCommonR.string.sync_upgrade_failed),
            action = { TvButton(stringResource(CoreCommonR.string.action_retry), upgrade::refreshTargets) }
        )
        else -> TvNotice(stringResource(CoreCommonR.string.sync_upgrade_status_loading), busy = true)
    }
}

@Composable
internal fun configuredLabel(configured: Boolean): String =
    stringResource(if (configured) CoreCommonR.string.settings_configured else CoreCommonR.string.settings_not_configured)

/** 同步结果用提示说一声；开着面板时错误留在表格里显示，等面板关了再说 */
@Composable
internal fun TvSyncMessages(success: UiText?, error: UiText?, clear: () -> Unit) {
    val tv = LocalTv.current
    val resources = LocalResources.current
    val open = tv.panels.content != null
    LaunchedEffect(success, error, open) {
        val message = success ?: error ?: return@LaunchedEffect
        if (open && error != null) return@LaunchedEffect
        tv.tell(message.resolve(resources))
        clear()
    }
}

/** 配置好以后的几行：立即同步、自动同步和清除，两种同步都一样 */
@Composable
internal fun TvSyncActions(
    key: String,
    syncing: Boolean,
    lastSync: Long,
    onSync: () -> Unit,
    auto: Boolean,
    autoSummary: String,
    onAuto: (Boolean) -> Unit,
    clearMessage: String,
    onClear: () -> Unit
) {
    val tv = LocalTv.current
    TvOptionRow(
        title = stringResource(CoreCommonR.string.sync_now),
        summary = lastSyncLabel(lastSync),
        enabled = !syncing,
        focusKey = "$key/now",
        onClick = onSync
    )
    TvSwitchRow(stringResource(CoreCommonR.string.sync_auto), auto, focusKey = "$key/auto", summary = autoSummary, onChange = onAuto)
    val clear = stringResource(CoreCommonR.string.settings_clear_config)
    TvOptionRow(title = clear, focusKey = "$key/clear", onClick = {
        tv.panels.show(clear) { TvConfirm(clearMessage, clear, tv.panels, Icons.Rounded.Delete, onClear) }
    })
}

@Composable
private fun lastSyncLabel(time: Long): String =
    if (time <= 0L) stringResource(CoreCommonR.string.sync_not_synced) else stringResource(CoreCommonR.string.sync_last_time, formatSyncTime(time))

@Composable
private fun TvWebDavForm(vm: WebDavSyncViewModel) {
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
