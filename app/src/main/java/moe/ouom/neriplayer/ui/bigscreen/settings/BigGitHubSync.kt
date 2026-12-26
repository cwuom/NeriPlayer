package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.sync.host.SyncProtocolUpgradeRepository
import moe.ouom.neriplayer.ui.bigscreen.component.BigForm
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.sync.upgrade.SyncProtocolUpgradeViewModel
import moe.ouom.neriplayer.ui.viewmodel.GitHubSyncUiState
import moe.ouom.neriplayer.ui.viewmodel.GitHubSyncViewModel

private const val Token = "token"
private const val Repository = "repository"

/** 手机上默认建的就是这个名字 */
private const val DefaultRepository = "neriplayer-backup"

@Composable
internal fun BigGitHubSyncRows(upgrade: SyncProtocolUpgradeViewModel) {
    val screen = LocalBigScreen.current
    val vm: GitHubSyncViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.initialize(screen.context) }
    BigSyncMessages(ui.successMessage, ui.errorMessage, vm::clearMessages)
    val title = stringResource(CoreCommonR.string.settings_backup_github_section)
    BigOptionRow(
        title = title,
        summary = if (ui.isConfigured) ui.repositoryLabel else stringResource(CoreCommonR.string.sync_config_desc),
        value = configuredLabel(ui.isConfigured),
        focusKey = "github",
        onClick = { screen.panels.show(title) { BigSyncReady(upgrade) { BigGitHubSetup(vm) } } }
    )
    if (!ui.isConfigured) return
    // 确认升级的时候可能换了仓库，重试要认准原来那个
    fun sync(target: String) {
        vm.performSyncForTarget(screen.context, target, onFinished = upgrade::refreshTargets) { challenge ->
            upgrade.requestUpgrade(challenge) { sync(challenge.targetId) }
        }
    }
    BigSyncActions(
        key = "github", syncing = ui.isSyncing, lastSync = ui.lastSyncTime, onSync = { sync(SyncProtocolUpgradeRepository.githubTargetHash(ui.repoOwner, ui.repoName)) },
        auto = ui.autoSyncEnabled, autoSummary = stringResource(CoreCommonR.string.sync_auto_desc),
        onAuto = { vm.toggleAutoSync(screen.context, it) },
        clearMessage = stringResource(CoreCommonR.string.sync_clear_config_desc),
        onClear = { vm.clearConfiguration(screen.context) }
    )
    val repo = AppContainer.settingsRepo
    BigEntrySwitch(AutoSettingsSchema.backup.silentGitHubSyncFailure, repo.silentGitHubSyncFailureFlow, repo::setSilentGitHubSyncFailure)
}

private val GitHubSyncUiState.repositoryLabel: String get() = "$repoOwner/$repoName"

/** 分两步：先验证 Token，再选仓库。已经选过仓库的只换 Token */
@Composable
private fun BigGitHubSetup(vm: GitHubSyncViewModel) {
    val screen = LocalBigScreen.current
    val ui by vm.uiState.collectAsStateWithLifecycle()
    DisposableEffect(vm) {
        vm.resetTokenValidation()
        onDispose { vm.resetTokenValidation() }
    }
    val finished = ui.isConfigured && ui.tokenValid
    LaunchedEffect(finished) { if (finished) screen.panels.close() }
    if (ui.tokenValid) BigGitHubRepository(vm, ui) else BigGitHubToken(vm, ui)
}

@Composable
private fun BigGitHubToken(vm: GitHubSyncViewModel, ui: GitHubSyncUiState) {
    val screen = LocalBigScreen.current
    BigForm(
        fields = remember {
            listOf(BigFormField(Token, CoreCommonR.string.settings_github_token_label, type = KeyboardType.Password, hint = "ghp_xxxxxxxxxxxx"))
        },
        intro = stringResource(CoreCommonR.string.settings_github_token_permission),
        submitLabel = stringResource(CoreCommonR.string.sync_verify_token),
        busy = ui.isValidating,
        message = ui.errorMessage?.resolve(LocalResources.current)
    ) { vm.validateToken(screen.context, it.getValue(Token)) }
}

/** 电视多半是第二台设备，仓库在手机上已经建好了，所以先列出用现有的 */
@Composable
private fun BigGitHubRepository(vm: GitHubSyncViewModel, ui: GitHubSyncUiState) {
    val screen = LocalBigScreen.current
    var existing by remember { mutableStateOf<Boolean?>(null) }
    val message = ui.errorMessage?.resolve(LocalResources.current)
    val busy = ui.isCheckingRepo || ui.isCreatingRepo
    when (existing) {
        null -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BigOptionRow(
                stringResource(CoreCommonR.string.sync_use_existing_repo), icon = Icons.Rounded.FolderOpen,
                summary = "${ui.username}/$DefaultRepository", onClick = { existing = true }
            )
            BigOptionRow(
                stringResource(CoreCommonR.string.sync_create_new_repo), icon = Icons.Rounded.Add,
                summary = DefaultRepository, onClick = { existing = false }
            )
        }
        true -> BigForm(
            fields = remember {
                listOf(BigFormField(Repository, CoreCommonR.string.sync_repo_full_name, "${ui.username}/$DefaultRepository", KeyboardType.Uri))
            },
            submitLabel = stringResource(CoreCommonR.string.action_done), busy = busy, message = message
        ) { vm.useExistingRepository(screen.context, it.getValue(Repository)) }
        false -> BigForm(
            fields = remember { listOf(BigFormField(Repository, CoreCommonR.string.sync_repo_name, DefaultRepository, KeyboardType.Uri)) },
            submitLabel = stringResource(CoreCommonR.string.action_done), busy = busy, message = message
        ) { vm.createRepository(screen.context, it.getValue(Repository)) }
    }
}
