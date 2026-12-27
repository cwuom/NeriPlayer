package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.ui.component.control.Button
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadErrorText
import moe.ouom.neriplayer.ui.component.playlist.playlistLoadFailure
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistSegmentedToggle
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField

private const val PICKER_TAG = "PlaylistSourcePicker"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistSourcePickerSheet(
    existingSources: List<PlaylistSyncSource>,
    offlineMode: Boolean,
    hasLogin: (PlaylistSyncSourceType) -> Boolean,
    loadCandidates: suspend (PlaylistSyncSourceType) -> List<PlaylistSyncSourceCandidate>,
    onConfirm: (List<PlaylistSyncSourceCandidate>) -> Unit,
    onDismissRequest: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableStateOf(PlaylistSyncSourceType.NETEASE_PLAYLIST) }
    var searchQuery by remember { mutableStateOf("") }
    var refreshNonce by remember { mutableStateOf(0) }

    // 选择草稿仅在面板打开时初始化一次，避免后台同步更新来源状态/时间戳时冲掉用户未保存的勾选改动
    // 顺序就是来源的先后，已有的在前，新选的接在后面
    var selected by remember {
        mutableStateOf<Map<String, PlaylistSyncSourceCandidate>>(
            existingSources.associate { it.sourceKey to it.toCandidate() }
        )
    }

    val loadedByType = remember { mutableStateMapOf<PlaylistSyncSourceType, List<PlaylistSyncSourceCandidate>>() }
    val loadingByType = remember { mutableStateMapOf<PlaylistSyncSourceType, Boolean>() }
    val errorByType = remember { mutableStateMapOf<PlaylistSyncSourceType, UiText>() }

    LaunchedEffect(selectedTab, offlineMode, refreshNonce) {
        if (offlineMode || !hasLogin(selectedTab) || selectedTab in loadedByType) return@LaunchedEffect
        loadingByType[selectedTab] = true
        errorByType.remove(selectedTab)
        try {
            loadedByType[selectedTab] = loadCandidates(selectedTab)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(PICKER_TAG, "Failed to load candidates for $selectedTab", error)
            errorByType[selectedTab] = candidateLoadErrorText(error)
        } finally {
            loadingByType[selectedTab] = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        scrimColor = Color.Black.copy(alpha = 0.46f),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f))
        }
    ) {
        PlaylistSourcePickerContent(
            selectedTab = selectedTab,
            onSelectTab = { selectedTab = it },
            searchQuery = searchQuery,
            onSearchQueryChange = { searchQuery = it },
            offlineMode = offlineMode,
            loggedIn = hasLogin(selectedTab),
            loading = loadingByType[selectedTab] == true,
            errorMessage = errorByType[selectedTab]?.asString(),
            candidates = loadedByType[selectedTab].orEmpty(),
            selectedKeys = selected.keys,
            onToggleCandidate = { candidate ->
                val key = candidate.sourceKey
                selected = if (key in selected) selected - key else selected + (key to candidate)
            },
            onRefresh = {
                loadedByType.remove(selectedTab)
                refreshNonce += 1
            },
            onConfirm = { onConfirm(selected.values.toList()) },
            onCancel = onDismissRequest
        )
    }
}

private fun PlaylistSyncSource.toCandidate() = PlaylistSyncSourceCandidate(
    sourceType = sourceType,
    remoteId = remoteId,
    remoteSubId = remoteSubId,
    displayName = displayName,
    coverUrl = coverUrl,
    trackCount = lastTrackCount
)

internal fun candidateLoadErrorText(error: Exception): UiText =
    if (error is PlaylistSourceAuthRequiredException) {
        UiText.Resource(AppR.string.playlist_source_sync_status_auth_required)
    } else {
        playlistLoadErrorText(playlistLoadFailure(error))
    }

@Composable
internal fun PlaylistSourcePickerContent(
    selectedTab: PlaylistSyncSourceType,
    onSelectTab: (PlaylistSyncSourceType) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    offlineMode: Boolean,
    loggedIn: Boolean,
    loading: Boolean,
    errorMessage: String?,
    candidates: List<PlaylistSyncSourceCandidate>,
    selectedKeys: Set<String>,
    onToggleCandidate: (PlaylistSyncSourceCandidate) -> Unit,
    onRefresh: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.56f).dp
    val filtered = remember(candidates, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) candidates
        else candidates.filter {
            it.displayName.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(AppR.string.playlist_source_sync_picker_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            if (!offlineMode && loggedIn) {
                HapticIconButton(onClick = onRefresh, enabled = !loading) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(CoreCommonR.string.action_retry)
                    )
                }
            }
            HapticIconButton(onClick = onCancel) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(CoreCommonR.string.action_cancel)
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        val tabs = listOf(
            PlaylistSyncSourceType.NETEASE_PLAYLIST,
            PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER
        )
        PlaylistSegmentedToggle(
            labels = listOf(
                stringResource(AppR.string.playlist_source_sync_platform_netease),
                stringResource(AppR.string.playlist_source_sync_platform_bilibili)
            ),
            selectedIndex = tabs.indexOf(selectedTab).coerceAtLeast(0),
            onSelect = { index -> onSelectTab(tabs[index]) },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))
        MiuixSettingsTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = { Text(stringResource(AppR.string.playlist_source_sync_search_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))
        PickerBodySection(
            offlineMode = offlineMode,
            loggedIn = loggedIn,
            loading = loading,
            errorMessage = errorMessage,
            filtered = filtered,
            selectedKeys = selectedKeys,
            onToggleCandidate = onToggleCandidate,
            onRefresh = onRefresh,
            // 横屏或弹出键盘时先让出下面的保存按钮
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(min = 180.dp, max = maxListHeight)
        )

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HapticTextButton(onClick = onCancel) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
            Button(onClick = onConfirm) {
                Text(
                    stringResource(
                        AppR.string.playlist_source_sync_picker_confirm,
                        selectedKeys.size
                    )
                )
            }
        }
    }
}

@Composable
private fun PickerBodySection(
    offlineMode: Boolean,
    loggedIn: Boolean,
    loading: Boolean,
    errorMessage: String?,
    filtered: List<PlaylistSyncSourceCandidate>,
    selectedKeys: Set<String>,
    onToggleCandidate: (PlaylistSyncSourceCandidate) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    when {
        offlineMode -> PickerMessageBox(stringResource(AppR.string.playlist_source_sync_offline_notice), modifier)
        !loggedIn -> PickerMessageBox(stringResource(AppR.string.playlist_source_sync_login_required), modifier)
        loading -> Box(modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
        }
        errorMessage != null -> Column(
            modifier = modifier,
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
            HapticTextButton(onClick = onRefresh) {
                Text(stringResource(CoreCommonR.string.action_retry))
            }
        }
        filtered.isEmpty() -> PickerMessageBox(
            stringResource(AppR.string.playlist_source_sync_picker_empty),
            modifier
        )
        else -> LazyColumn(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(items = filtered, key = { it.sourceKey }) { candidate ->
                CandidateRow(
                    candidate = candidate,
                    checked = candidate.sourceKey in selectedKeys,
                    onClick = { onToggleCandidate(candidate) }
                )
            }
        }
    }
}

@Composable
private fun PickerMessageBox(message: String, modifier: Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CandidateRow(
    candidate: PlaylistSyncSourceCandidate,
    checked: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = { onClick() })
        if (!candidate.coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(candidate.coverUrl).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = candidate.displayName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val countText = pluralStringResource(
                AppR.plurals.library_song_count,
                candidate.trackCount,
                candidate.trackCount
            )
            val sub = listOf(countText, candidate.subtitle.takeIf { it.isNotBlank() })
                .filterNotNull()
                .joinToString(" · ")
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
