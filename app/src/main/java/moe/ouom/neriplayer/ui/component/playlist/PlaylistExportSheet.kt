package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import moe.ouom.neriplayer.ui.component.overlay.DialogButtonHeight
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.SheetTitleInset
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import java.util.concurrent.atomic.AtomicBoolean
import moe.ouom.neriplayer.R as AppR

private class PendingPlaylistExport(
    val targetName: String,
    val onConfirm: () -> Unit
)

/** 选中的歌都在同一台音乐服务器上时，还可以加进那台服务器的歌单 */
internal class ServerPlaylistExport(
    val targets: ServerPlaylistTargets,
    val onCreate: (String) -> Unit,
    val onAdd: (ServerAlbum) -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistExportSheet(
    title: String,
    playlists: List<LocalPlaylist>,
    selectedCount: Int,
    onDismissRequest: () -> Unit,
    onCreateAndExport: (String) -> Unit,
    onExportToPlaylist: (LocalPlaylist) -> Unit,
    createActionLabel: String? = null,
    confirmationTitle: String? = null,
    confirmationMessage: ((String) -> String)? = null,
    confirmActionLabel: String? = null,
    server: ServerPlaylistExport? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // 服务器歌单晚到时插在最前面，列表回到顶部才看得见
    val playlistListState = remember(server != null) { LazyListState() }
    var newName by remember { mutableStateOf("") }
    var pendingExport by remember { mutableStateOf<PendingPlaylistExport?>(null) }
    val resolvedCreateActionLabel =
        createActionLabel ?: stringResource(CoreCommonR.string.playlist_create_and_export)

    // 选好歌单以后页面马上退出多选，面板收起的途中还是刚才那个数
    var shownCount by remember { mutableIntStateOf(selectedCount) }
    if (selectedCount > 0) shownCount = selectedCount

    fun clearPendingExport() {
        pendingExport = null
    }

    fun dismissAnimated() {
        clearPendingExport()
        scope.launch {
            runCatching { sheetState.hide() }
            onDismissRequest()
        }
    }

    fun runThenDismiss(action: () -> Unit) {
        action()
        dismissAnimated()
    }

    fun requestExportConfirmation(targetName: String, action: () -> Unit) {
        if (pendingExport != null) return
        pendingExport = PendingPlaylistExport(targetName) {
            runThenDismiss(action)
        }
    }

    ModalBottomSheet(
        onDismissRequest = { dismissAnimated() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.bottomSheetScrollGuard()) {
            SheetHeader(
                title = title,
                subtitle = pluralStringResource(
                    AppR.plurals.common_selected_count,
                    shownCount,
                    shownCount
                )
            )
            Column(
                modifier = Modifier.padding(horizontal = SheetTitleInset),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MiuixSettingsTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text(stringResource(CoreCommonR.string.playlist_create_name)) },
                    singleLine = true
                )
                MiuixSettingsButton(
                    modifier = Modifier.fillMaxWidth().heightIn(min = DialogButtonHeight),
                    enabled = newName.isNotBlank() && selectedCount > 0,
                    onClick = {
                        val name = newName.trim()
                        if (name.isBlank()) return@MiuixSettingsButton
                        requestExportConfirmation(name) { onCreateAndExport(name) }
                    }
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(resolvedCreateActionLabel)
                }
                if (server != null) MiuixSettingsOutlinedButton(
                    modifier = Modifier.fillMaxWidth().heightIn(min = DialogButtonHeight),
                    enabled = newName.isNotBlank() && selectedCount > 0,
                    onClick = {
                        val name = newName.trim()
                        requestExportConfirmation(name) { server.onCreate(name) }
                    }
                ) { Text(stringResource(CoreCommonR.string.server_playlist_create_add)) }
            }

            LazyColumn(
                state = playlistListState,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .playlistExportListHeight()
                    .sheetEdgeFade(
                        color = MaterialTheme.colorScheme.surface,
                        hiddenAbove = { if (playlistListState.canScrollBackward) Int.MAX_VALUE else 0 },
                        hiddenBelow = { if (playlistListState.canScrollForward) Int.MAX_VALUE else 0 }
                    ),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                if (server != null) serverPlaylistChoices(server.targets, rowModifier = { playlist ->
                    Modifier.playlistExportRowClick(enabled = pendingExport == null) {
                        context.performHapticFeedback()
                        requestExportConfirmation(playlist.name) { server.onAdd(playlist) }
                    }
                })
                items(playlists, key = { it.id }) { playlist ->
                    PlaylistChoiceRow(
                        name = playlist.name,
                        summary = playlistSongCount(playlist.songs.size),
                        modifier = Modifier.playlistExportRowClick(enabled = pendingExport == null) {
                            context.performHapticFeedback()
                            requestExportConfirmation(playlist.name) {
                                onExportToPlaylist(playlist)
                            }
                        }
                    ) { LocalPlaylistChoiceCover(playlist) }
                }
            }
        }
    }

    pendingExport?.let { export ->
        AlertDialog(
            onDismissRequest = {
                clearPendingExport()
            },
            title = { Text(confirmationTitle ?: stringResource(CoreCommonR.string.playlist_batch_export_confirm_title)) },
            text = {
                DialogMessage(
                    confirmationMessage?.invoke(export.targetName) ?: pluralStringResource(
                        AppR.plurals.playlist_batch_export_confirm_message,
                        selectedCount,
                        selectedCount,
                        export.targetName
                    )
                )
            },
            confirmButton = {
                HapticTextButton(
                    onClick = {
                        val action = export.onConfirm
                        clearPendingExport()
                        action()
                    }
                ) {
                    Text(confirmActionLabel ?: stringResource(CoreCommonR.string.playlist_batch_export_confirm_button))
                }
            },
            dismissButton = {
                HapticTextButton(
                    onClick = {
                        clearPendingExport()
                    }
                ) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
            }
        )
    }
}

internal fun Modifier.playlistExportRowClick(
    enabled: Boolean,
    onClick: () -> Unit
): Modifier = composed {
    val currentOnClick by rememberUpdatedState(onClick)
    val regularClickHandled = remember { AtomicBoolean(false) }

    pointerInput(enabled) {
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial
            )
            regularClickHandled.set(false)
            val touchSlopSquared = viewConfiguration.touchSlop * viewConfiguration.touchSlop
            var movedBeyondTapSlop = false

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val distanceX = change.position.x - down.position.x
                val distanceY = change.position.y - down.position.y
                if (distanceX * distanceX + distanceY * distanceY > touchSlopSquared) {
                    movedBeyondTapSlop = true
                }
                if (!change.pressed) {
                    if (enabled && !movedBeyondTapSlop && !regularClickHandled.get()) {
                        currentOnClick()
                    }
                    break
                }
            }
        }
    }.clickable(
        enabled = enabled,
        onClick = {
            regularClickHandled.set(true)
            currentOnClick()
        }
    )
}
