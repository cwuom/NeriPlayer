package moe.ouom.neriplayer.ui.screen.tab.settings.component.backup

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.tab.settings.component/SettingsBackupRestoreSection
 * Updated: 2026/3/23
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.data.sync.host.SyncProtocolUpgradeRepository
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistorySyncPreferences
import moe.ouom.neriplayer.data.sync.store.preferences.PlayHistoryUpdateMode
import moe.ouom.neriplayer.data.sync.store.secure.SyncStorageUnavailableException
import moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card.DataSaverWarningDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card.GitHubSyncCard
import moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card.LocalBackupCard
import moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card.PlayHistoryModeDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card.PlayHistorySyncCard
import moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card.SyncMessagesCard
import moe.ouom.neriplayer.ui.screen.tab.settings.component.backup.card.WebDavSyncCard
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.state.collectAsStateWithLifecycleCompat
import moe.ouom.neriplayer.ui.sync.upgrade.SyncProtocolUpgradeWarning
import moe.ouom.neriplayer.ui.sync.upgrade.rememberSyncProtocolUpgradeViewModel
import moe.ouom.neriplayer.ui.viewmodel.BackupRestoreUiState
import moe.ouom.neriplayer.ui.viewmodel.ConfigTransferUiState
import moe.ouom.neriplayer.ui.viewmodel.GitHubSyncUiState
import moe.ouom.neriplayer.ui.viewmodel.GitHubSyncViewModel
import moe.ouom.neriplayer.ui.viewmodel.WebDavSyncUiState
import moe.ouom.neriplayer.ui.viewmodel.WebDavSyncViewModel

@Composable
internal fun SettingsBackupRestoreSection(
    currentPlaylistCount: Int,
    backupRestoreUiState: BackupRestoreUiState,
    configTransferUiState: ConfigTransferUiState,
    onExportClick: () -> Unit,
    onImportClick: () -> Unit,
    onExportConfigClick: () -> Unit,
    onImportConfigClick: () -> Unit,
    onClearExportStatus: () -> Unit,
    onClearImportStatus: () -> Unit,
    onClearConfigExportStatus: () -> Unit,
    onClearConfigImportStatus: () -> Unit,
    autoSettingsRepository: AutoSettingsRepository,
    scope: kotlinx.coroutines.CoroutineScope,
    showGitHubConfigDialog: Boolean,
    showWebDavConfigDialog: Boolean,
    onOpenGitHubConfig: () -> Unit,
    onOpenClearGitHubConfig: () -> Unit,
    onOpenWebDavConfig: () -> Unit,
    onOpenClearWebDavConfig: () -> Unit,
    cardIndex: Int? = null
) {
    fun shouldShowCard(index: Int): Boolean = cardIndex == null || cardIndex == index

    val context = androidx.compose.ui.platform.LocalContext.current
    val applicationContext = context.applicationContext
    val syncUpgradeVm = rememberSyncProtocolUpgradeViewModel()
    val syncUpgradeState by syncUpgradeVm.uiState.collectAsStateWithLifecycleCompat()
    val needsGitHubState = shouldShowCard(2) || shouldShowCard(4)
    val needsWebDavState = shouldShowCard(3) || shouldShowCard(4)
    val needsPlayHistoryMode = shouldShowCard(1)
    val needsDataSaverMode = shouldShowCard(2)
    val githubVm: GitHubSyncViewModel? = if (needsGitHubState) {
        viewModel<GitHubSyncViewModel>()
    } else {
        null
    }
    val webDavVm: WebDavSyncViewModel? = if (needsWebDavState) {
        viewModel<WebDavSyncViewModel>()
    } else {
        null
    }
    val githubState = if (githubVm != null) {
        githubVm.uiState.collectAsStateWithLifecycleCompat().value
    } else {
        GitHubSyncUiState()
    }
    val webDavState = if (webDavVm != null) {
        webDavVm.uiState.collectAsStateWithLifecycleCompat().value
    } else {
        WebDavSyncUiState()
    }
    val githubTarget = if (githubState.isConfigured) {
        SyncProtocolUpgradeRepository.githubTargetHash(githubState.repoOwner, githubState.repoName)
    } else null
    val webDavTarget = if (webDavState.isConfigured) {
        SyncProtocolUpgradeRepository.webDavTargetHash(
            webDavState.serverUrl, webDavState.basePath, webDavState.username
        )
    } else null
    LaunchedEffect(githubTarget, webDavTarget, configTransferUiState.lastImportSuccess) {
        syncUpgradeVm.refreshTargets()
    }
    fun performGitHubSync(targetId: String) {
        githubVm?.performSyncForTarget(context, targetId, onFinished = syncUpgradeVm::refreshTargets) { challenge ->
            syncUpgradeVm.requestUpgrade(challenge) { performGitHubSync(challenge.targetId) }
        }
    }
    fun requestGitHubSync() {
        val targetId = githubTarget ?: return
        syncUpgradeVm.requestSync(targetId) { performGitHubSync(targetId) }
    }
    fun performWebDavSync(targetId: String) {
        webDavVm?.performSyncForTarget(context, targetId, onFinished = syncUpgradeVm::refreshTargets) { challenge ->
            syncUpgradeVm.requestUpgrade(challenge) { performWebDavSync(challenge.targetId) }
        }
    }
    fun requestWebDavSync() {
        val targetId = webDavTarget ?: return
        syncUpgradeVm.requestSync(targetId) { performWebDavSync(targetId) }
    }
    var showPlayHistoryModeDialog by remember { mutableStateOf(false) }
    var currentMode by remember { mutableStateOf<PlayHistoryUpdateMode?>(null) }
    var dataSaverMode by remember { mutableStateOf<Boolean?>(null) }
    var pendingDataSaverMode by remember { mutableStateOf<Boolean?>(null) }
    var pendingDataSaverGeneration by remember { mutableLongStateOf(0L) }
    var preferenceLoadFailed by remember { mutableStateOf(false) }
    var preferenceReload by remember { mutableIntStateOf(0) }
    var dataSaverSaveFailed by remember { mutableStateOf(false) }
    var isSavingDataSaver by remember { mutableStateOf(false) }
    var lastObservedImportState by remember { mutableStateOf<Pair<Boolean, Boolean?>?>(null) }

    githubVm?.let { viewModel ->
        LaunchedEffect(viewModel, applicationContext) {
            withContext(Dispatchers.IO) {
                viewModel.initialize(applicationContext)
            }
        }
    }
    webDavVm?.let { viewModel ->
        LaunchedEffect(viewModel, applicationContext) {
            withContext(Dispatchers.IO) {
                viewModel.initialize(applicationContext)
            }
        }
    }
    LaunchedEffect(
        needsPlayHistoryMode,
        needsDataSaverMode,
        applicationContext,
        configTransferUiState.isImporting,
        configTransferUiState.lastImportSuccess,
        preferenceReload
    ) {
        val pendingGenerationAtLoad = pendingDataSaverGeneration
        val importState = configTransferUiState.isImporting to configTransferUiState.lastImportSuccess
        val importChanged = lastObservedImportState != importState
        lastObservedImportState = importState
        var preferenceReadSucceeded = true
        if (needsPlayHistoryMode || needsDataSaverMode) {
            val loaded = withContext(Dispatchers.IO) {
                loadBackupSyncPreferenceSnapshot(
                    context = applicationContext,
                    needsPlayHistoryMode = needsPlayHistoryMode,
                    needsDataSaverMode = needsDataSaverMode
                )
            }
            val snapshot = loaded.snapshot
            if (needsPlayHistoryMode) {
                snapshot.playHistoryUpdateMode?.let { currentMode = it }
            }
            if (needsDataSaverMode) {
                snapshot.dataSaverMode?.let { dataSaverMode = it }
            }
            preferenceReadSucceeded = loaded is BackupSyncPreferenceLoad.Loaded
            preferenceLoadFailed = !preferenceReadSucceeded
            if (preferenceReadSucceeded) dataSaverSaveFailed = false
        }
        if (preferenceReadSucceeded && !configTransferUiState.isImporting && configTransferUiState.lastImportSuccess == true) {
            withContext(Dispatchers.IO) {
                githubVm?.initialize(applicationContext)
                webDavVm?.initialize(applicationContext)
            }
            if (importChanged && pendingDataSaverGeneration == pendingGenerationAtLoad) {
                pendingDataSaverMode = null
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent)
    ) {
        val isSyncConfigDialogOpen = showGitHubConfigDialog || showWebDavConfigDialog
        val hasSyncMessage =
            !isSyncConfigDialogOpen &&
                (
                    githubState.errorMessage != null ||
                        githubState.successMessage != null ||
                        webDavState.errorMessage != null ||
                        webDavState.successMessage != null
                    )

        if (preferenceLoadFailed || dataSaverSaveFailed) {
            MiuixSettingsInlineMessage(
                message = stringResource(CoreCommonR.string.sync_secure_storage_unavailable),
                isSuccess = false
            )
            MiuixSettingsTextButton(onClick = { preferenceReload++ }) {
                Text(stringResource(CoreCommonR.string.action_retry))
            }
        }

        if (shouldShowCard(0)) {
            SyncProtocolUpgradeWarning(syncUpgradeState) { syncUpgradeVm.openConfirmation() }
        }

        if (shouldShowCard(0)) {
            LocalBackupCard(
                currentPlaylistCount = currentPlaylistCount,
                backupRestoreUiState = backupRestoreUiState,
                configTransferUiState = configTransferUiState,
                onExportClick = onExportClick,
                onImportClick = onImportClick,
                onExportConfigClick = onExportConfigClick,
                onImportConfigClick = onImportConfigClick,
                onClearExportStatus = onClearExportStatus,
                onClearImportStatus = onClearImportStatus,
                onClearConfigExportStatus = onClearConfigExportStatus,
                onClearConfigImportStatus = onClearConfigImportStatus
            )
        }

        if (cardIndex == null) Spacer(Modifier.height(12.dp))
        if (shouldShowCard(1)) {
            PlayHistorySyncCard(
                currentMode = currentMode,
                onOpenModeDialog = { showPlayHistoryModeDialog = true }
            )
        }

        if (cardIndex == null) Spacer(Modifier.height(12.dp))
        if (shouldShowCard(2)) {
            GitHubSyncCard(
                githubState = githubState,
                githubTarget = githubTarget,
                dataSaverMode = dataSaverMode,
                isSavingDataSaver = isSavingDataSaver,
                autoSettingsRepository = autoSettingsRepository,
                scope = scope,
                onAutoSyncChange = { githubVm?.toggleAutoSync(context, it) },
                onSyncNow = ::requestGitHubSync,
                onDataSaverChange = { enabled ->
                    pendingDataSaverGeneration++
                    pendingDataSaverMode = enabled
                },
                onOpenGitHubConfig = onOpenGitHubConfig,
                onOpenClearGitHubConfig = onOpenClearGitHubConfig
            )
        }

        if (cardIndex == null) Spacer(Modifier.height(12.dp))
        if (shouldShowCard(3)) {
            WebDavSyncCard(
                webDavState = webDavState,
                webDavTarget = webDavTarget,
                onAutoSyncChange = { webDavVm?.toggleAutoSync(context, it) },
                onSyncNow = ::requestWebDavSync,
                onOpenWebDavConfig = onOpenWebDavConfig,
                onOpenClearWebDavConfig = onOpenClearWebDavConfig
            )
        }

        if (hasSyncMessage && shouldShowCard(4)) {
            if (cardIndex == null) Spacer(Modifier.height(12.dp))
            SyncMessagesCard(
                githubState = githubState,
                webDavState = webDavState,
                onClearGitHubMessages = { githubVm?.clearMessages() },
                onClearWebDavMessages = { webDavVm?.clearMessages() }
            )
        }
    }

    currentMode?.takeIf { showPlayHistoryModeDialog }?.let { selectedMode ->
        PlayHistoryModeDialog(
            currentMode = selectedMode,
            onDismiss = { showPlayHistoryModeDialog = false },
            onSelect = { mode ->
                currentMode = mode
                scope.launch {
                    withContext(Dispatchers.IO) {
                        PlayHistorySyncPreferences(context.applicationContext)
                            .setUpdateMode(mode)
                    }
                }
                showPlayHistoryModeDialog = false
            }
        )
    }

    if (pendingDataSaverMode != null) {
        DataSaverWarningDialog(
            dataSaverSaveFailed = dataSaverSaveFailed,
            isSavingDataSaver = isSavingDataSaver,
            onConfirm = {
                val enabled = pendingDataSaverMode ?: return@DataSaverWarningDialog
                isSavingDataSaver = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { SecureTokenStorage(context.applicationContext).setDataSaverMode(enabled) }
                        dataSaverMode = enabled
                        pendingDataSaverMode = null
                        dataSaverSaveFailed = false
                        preferenceReload++
                    } catch (error: SyncStorageUnavailableException) {
                        NPLogger.w("BackupSyncPreferences", "Data saver mode not saved: enabled=$enabled", error)
                        dataSaverSaveFailed = true
                    } finally {
                        isSavingDataSaver = false
                    }
                }
            },
            onDismiss = { pendingDataSaverMode = null }
        )
    }
}
