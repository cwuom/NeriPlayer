package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.ui.component.control.Button
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.FilledTonalButton
import moe.ouom.neriplayer.ui.component.control.Switch
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@Composable
internal fun PlaylistSourceSyncSheet(
    playlistId: Long,
    playlistName: String,
    offlineMode: Boolean,
    onDismissRequest: () -> Unit,
    access: PlaylistSourceSyncAccess = rememberPlaylistSourceSyncAccess()
) {
    val manager = access.manager
    if (manager == null) {
        if (access.failed) UnavailableSyncSheet(playlistName, onDismissRequest)
        return
    }
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    // 还没读出来和真的没绑定要分开，没读出来就进选择面板，一保存会把已有的来源全解绑
    val loadedConfig by remember(manager, playlistId) { manager.observeConfig(playlistId).map(::LoadedSyncConfig) }
        .collectAsStateWithLifecycle(initialValue = null)
    val config = loadedConfig?.config
    val target by remember(manager, playlistId) { manager.observeNeteaseTarget(playlistId) }
        .collectAsStateWithLifecycle(initialValue = null)
    var verifying by remember(playlistId) { mutableStateOf(false) }
    val runtimeStates by manager.runtimeStates.collectAsStateWithLifecycle()
    val syncing = runtimeStates[playlistId]?.syncing == true
    // 打开选择面板时绑定着哪些来源，不为空就是面板开着；保存时只算和它不同的地方
    var pickerSources by remember { mutableStateOf<List<PlaylistSyncSource>?>(null) }
    // 面板盖住了页面底部的提示条，结果直接写在面板里
    var resultMessage by remember { mutableStateOf<String?>(null) }

    SourceSyncBottomSheet(onDismissRequest) {
        PlaylistSourceSyncSheetContent(
            playlistName = playlistName,
            config = config,
            loading = loadedConfig == null,
            syncing = syncing,
            offlineMode = offlineMode,
            resultMessage = resultMessage.takeUnless { syncing },
            onSyncNow = {
                scope.launch {
                    val result: PlaylistSourceSyncResult = manager.syncPlaylist(
                        playlistId = playlistId,
                        forceRefresh = true,
                        respectCooldown = false
                    )
                    resultMessage = formatPlaylistSourceSyncResult(resources, result)
                }
            },
            onToggleAutoSync = { enabled ->
                scope.launch { manager.setAutoSyncEnabled(playlistId, enabled) }
            },
            onToggleSource = { sourceKey, enabled ->
                scope.launch { manager.setSourceEnabled(playlistId, sourceKey, enabled) }
            },
            onRemoveSource = { sourceKey, removeSongs ->
                scope.launch {
                    val removed = manager.removeSource(playlistId, sourceKey, removeSongs)
                    if (removed == null) {
                        resultMessage = resources.getString(CoreCommonR.string.local_playlist_initialization_failed)
                    } else if (removeSongs && removed > 0) {
                        resultMessage = resources.getQuantityString(
                            AppR.plurals.playlist_source_sync_removed_songs,
                            removed,
                            removed
                        )
                    }
                }
            },
            neteaseTarget = target,
            verifying = verifying,
            onToggleTarget = { remoteId, enabled ->
                verifying = true
                resultMessage = null
                scope.launch {
                    try {
                        if (!manager.setNeteaseTarget(playlistId, remoteId, enabled)) {
                            resultMessage = resources.getString(AppR.string.playlist_source_link_unavailable)
                        }
                    } finally {
                        verifying = false
                    }
                }
            },
            onOpenPicker = { pickerSources = config?.sources.orEmpty() }
        )
    }

    pickerSources?.let { shownSources ->
        PlaylistSourcePickerSheet(
            existingSources = shownSources,
            offlineMode = offlineMode,
            hasLogin = manager::hasLogin,
            loadCandidates = manager::loadCandidates,
            onConfirm = { candidates: List<PlaylistSyncSourceCandidate> ->
                pickerSources = null
                scope.launch {
                    val result = manager.saveConfigAndSync(
                        playlistId = playlistId,
                        autoSyncEnabled = config?.autoSyncEnabled ?: true,
                        candidates = candidates,
                        shownSourceKeys = shownSources.mapTo(HashSet()) { it.sourceKey },
                        triggerImmediateSync = !offlineMode && candidates.isNotEmpty()
                    )
                    if (result != null) {
                        resultMessage = formatPlaylistSourceSyncResult(resources, result)
                    }
                }
            },
            onDismissRequest = { pickerSources = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourceSyncBottomSheet(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        scrimColor = Color.Black.copy(alpha = 0.46f),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f))
        }
    ) { content() }
}

/** 账号存储没打开时也要有东西可看，不然按钮点了像没反应 */
@Composable
private fun UnavailableSyncSheet(playlistName: String, onDismissRequest: () -> Unit) {
    SourceSyncBottomSheet(onDismissRequest) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 22.dp)) {
            SyncSheetHeader(playlistName, hasEnabledSources = false, syncing = false, offlineMode = false, onSyncNow = {})
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(AppR.string.playlist_source_sync_status_failed),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(14.dp))
            FilledTonalButton(onClick = ::openPlaylistSourceSyncAgain, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(AppR.string.playlist_source_sync_retry))
            }
        }
    }
}

private class LoadedSyncConfig(val config: PlaylistSyncConfig?)

@Composable
internal fun PlaylistSourceSyncSheetContent(
    playlistName: String,
    config: PlaylistSyncConfig?,
    loading: Boolean,
    syncing: Boolean,
    offlineMode: Boolean,
    resultMessage: String?,
    onSyncNow: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onToggleSource: (String, Boolean) -> Unit,
    onRemoveSource: (String, Boolean) -> Unit,
    onOpenPicker: () -> Unit,
    neteaseTarget: Long? = null,
    verifying: Boolean = false,
    onToggleTarget: (Long, Boolean) -> Unit = { _, _ -> }
) {
    val sources = config?.sources.orEmpty()
    var pendingRemove by remember { mutableStateOf<PlaylistSyncSource?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 22.dp)
    ) {
        SyncSheetHeader(
            playlistName = playlistName,
            hasEnabledSources = config?.enabledSources?.isNotEmpty() == true,
            syncing = syncing,
            offlineMode = offlineMode,
            onSyncNow = onSyncNow
        )

        if (neteaseTarget == null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(AppR.string.playlist_source_sync_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        resultMessage?.let { message ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (loading) return@Column
        if (sources.isEmpty()) {
            Spacer(Modifier.height(18.dp))
            EmptySourcesCard(onOpenPicker = onOpenPicker)
        } else {
            Spacer(Modifier.height(12.dp))
            AutoSyncToggleRow(
                enabled = config?.autoSyncEnabled ?: true,
                lastSyncedAt = config?.lastSyncedAt ?: 0L,
                onCheckedChange = onToggleAutoSync
            )
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sources.forEach { source ->
                    key(source.sourceKey) {
                        BoundSourceRow(
                            source = source,
                            onToggleEnabled = { onToggleSource(source.sourceKey, it) },
                            onRequestRemove = { pendingRemove = source },
                            showLink = config?.autoSyncEnabled == true && source.enabled &&
                                source.sourceType == PlaylistSyncSourceType.NETEASE_PLAYLIST &&
                                (neteaseTarget == null || neteaseTarget == source.remoteId),
                            linked = neteaseTarget == source.remoteId,
                            canChangeLink = !verifying && (!offlineMode || neteaseTarget == source.remoteId),
                            onToggleLink = { onToggleTarget(source.remoteId, it) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            FilledTonalButton(
                onClick = onOpenPicker,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(AppR.string.playlist_source_sync_add_sources))
            }
        }
    }

    pendingRemove?.let { target ->
        RemoveSourceConfirmDialog(
            source = target,
            onKeepSongs = {
                pendingRemove = null
                onRemoveSource(target.sourceKey, false)
            },
            onRemoveSongs = {
                pendingRemove = null
                onRemoveSource(target.sourceKey, true)
            },
            onDismiss = { pendingRemove = null }
        )
    }
}

@Composable
private fun SyncSheetHeader(
    playlistName: String,
    hasEnabledSources: Boolean,
    syncing: Boolean,
    offlineMode: Boolean,
    onSyncNow: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(AppR.string.playlist_source_sync_title),
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = playlistName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (hasEnabledSources) {
            FilledTonalButton(
                onClick = onSyncNow,
                enabled = !syncing && !offlineMode
            ) {
                if (syncing) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(
                        if (syncing) AppR.string.playlist_source_sync_syncing
                        else AppR.string.playlist_source_sync_now
                    )
                )
            }
        }
    }
}

@Composable
private fun AutoSyncToggleRow(
    enabled: Boolean,
    lastSyncedAt: Long,
    onCheckedChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(AppR.string.playlist_source_sync_auto_toggle),
                style = MaterialTheme.typography.titleSmall
            )
            val subtitle = if (lastSyncedAt > 0L) {
                val formatted = DateUtils.getRelativeTimeSpanString(
                    lastSyncedAt,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                ).toString()
                stringResource(AppR.string.playlist_source_sync_last_synced, formatted)
            } else {
                stringResource(AppR.string.playlist_source_sync_never_synced)
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = enabled, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun EmptySourcesCard(onOpenPicker: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(AppR.string.playlist_source_sync_empty_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(AppR.string.playlist_source_sync_empty_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onOpenPicker) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(AppR.string.playlist_source_sync_select_sources))
            }
        }
    }
}

@Composable
private fun BoundSourceRow(
    source: PlaylistSyncSource,
    onToggleEnabled: (Boolean) -> Unit,
    onRequestRemove: () -> Unit,
    showLink: Boolean,
    linked: Boolean,
    canChangeLink: Boolean,
    onToggleLink: (Boolean) -> Unit
) {
    val platformLabel = stringResource(source.sourceType.labelRes())
    val statusLabel = stringResource(source.lastStatus.labelRes())
    val countText = pluralStringResource(
        AppR.plurals.library_song_count,
        source.lastTrackCount,
        source.lastTrackCount
    )
    val statusColor = if (source.lastStatus.isError()) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = source.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$platformLabel · $countText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (source.lastStatus != PlaylistSyncSourceStatus.IDLE) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Switch(checked = source.enabled, onCheckedChange = onToggleEnabled)
            HapticIconButton(onClick = onRequestRemove) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(AppR.string.playlist_source_sync_remove_source)
                )
            }
        }
        if (showLink) {
            val title = stringResource(AppR.string.playlist_source_link_title)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        stringResource(AppR.string.playlist_source_link_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = linked,
                    enabled = canChangeLink,
                    onCheckedChange = onToggleLink,
                    modifier = Modifier.semantics { contentDescription = "$title · ${source.displayName}" }
                )
            }
        }
    }
}

@Composable
private fun RemoveSourceConfirmDialog(
    source: PlaylistSyncSource,
    onKeepSongs: () -> Unit,
    onRemoveSongs: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.playlist_source_sync_remove_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(
                        AppR.string.playlist_source_sync_remove_message,
                        source.displayName
                    )
                )
                HapticTextButton(onClick = onRemoveSongs) {
                    Text(
                        text = stringResource(AppR.string.playlist_source_sync_remove_with_songs),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            HapticTextButton(onClick = onKeepSongs) {
                Text(stringResource(AppR.string.playlist_source_sync_remove_keep_songs))
            }
        },
        dismissButton = {
            HapticTextButton(onClick = onDismiss) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
        }
    )
}
