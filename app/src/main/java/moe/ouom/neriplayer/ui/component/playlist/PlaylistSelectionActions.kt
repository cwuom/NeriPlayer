package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.LowPriority
import androidx.compose.material.icons.outlined.Sync
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.ui.screen.mod.ModMenuItems
import moe.ouom.neriplayer.ui.screen.mod.place.LocalModMenu

@Composable
internal fun PlaylistSelectionActions(
    allSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    canExport: Boolean,
    onExport: () -> Unit,
    canSync: Boolean = false,
    onSync: (() -> Unit)? = null,
    canInsert: Boolean = false,
    onInsert: (() -> Unit)? = null,
    canCurateLocalAssets: Boolean = false,
    onCurateLocalAssets: (() -> Unit)? = null,
    selectedSongs: () -> List<SongItem> = { emptyList() }
) {
    val forMods = selectionForMods(selectedSongs)
    val hasOwnMenu = onInsert != null || onCurateLocalAssets != null || onSync != null
    Row {
        HapticIconButton(onClick = onToggleSelectAll) {
            Icon(
                imageVector = if (allSelected) {
                    Icons.Filled.CheckBox
                } else {
                    Icons.Filled.CheckBoxOutlineBlank
                },
                contentDescription = stringResource(
                    if (allSelected) {
                        CoreCommonR.string.action_deselect_all
                    } else {
                        CoreCommonR.string.action_select_all
                    }
                )
            )
        }
        HapticIconButton(onClick = onExport, enabled = canExport) {
            Icon(
                Icons.AutoMirrored.Outlined.PlaylistAdd,
                contentDescription = stringResource(CoreCommonR.string.cd_export_playlist)
            )
        }
        if (hasOwnMenu || forMods != null) {
            PlaylistSelectionMoreMenu(
                canSync = canSync,
                onSync = onSync,
                canInsert = canInsert,
                onInsert = onInsert,
                canCurateLocalAssets = canCurateLocalAssets,
                onCurateLocalAssets = onCurateLocalAssets,
                enabled = hasOwnMenu || LocalModMenu.current?.wants(forMods) == true,
                forMods = forMods
            )
        }
    }
}

/** 有模组往多选里加了操作时才去数选了哪些歌 */
@Composable
private fun selectionForMods(selectedSongs: () -> List<SongItem>): ModSubject.Songs? =
    if (LocalModMenu.current?.wantsSongs == true) ModSubject.Songs(selectedSongs()) else null

@Composable
private fun PlaylistSelectionMoreMenu(
    canSync: Boolean,
    onSync: (() -> Unit)?,
    canInsert: Boolean,
    onInsert: (() -> Unit)?,
    canCurateLocalAssets: Boolean,
    onCurateLocalAssets: (() -> Unit)?,
    enabled: Boolean,
    forMods: ModSubject.Songs?
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        HapticIconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(Icons.Filled.MoreVert, stringResource(CoreCommonR.string.cd_more_actions))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onInsert != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(AppR.string.playlist_insert_action)) },
                    leadingIcon = { Icon(Icons.Outlined.LowPriority, contentDescription = null) },
                    enabled = canInsert,
                    onClick = {
                        expanded = false
                        onInsert()
                    }
                )
            }
            if (onCurateLocalAssets != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(AppR.string.local_curation_entry)) },
                    leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                    enabled = canCurateLocalAssets,
                    onClick = {
                        expanded = false
                        onCurateLocalAssets()
                    }
                )
            }
            if (onSync != null) {
                DropdownMenuItem(
                    text = {
                        Text(stringResource(CoreCommonR.string.local_playlist_sync_netease_playlist))
                    },
                    leadingIcon = { Icon(Icons.Outlined.Sync, contentDescription = null) },
                    enabled = canSync,
                    onClick = {
                        expanded = false
                        onSync()
                    }
                )
            }
            ModMenuItems(forMods) { expanded = false }
        }
    }
}
