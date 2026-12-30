package moe.ouom.neriplayer.ui.component.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AutoAwesome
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

/** 多选时顶栏右侧的操作。加入歌单、同步、下载、插入和移除都在底部的托盘上 */
@Composable
internal fun PlaylistSelectionActions(
    allSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    canCurate: Boolean = false,
    onCurate: (() -> Unit)? = null,
    selectedSongs: () -> List<SongItem> = { emptyList() }
) {
    val forMods = selectionForMods(selectedSongs)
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
        if (onCurate != null || forMods != null) {
            PlaylistSelectionMoreMenu(
                canCurate = canCurate,
                onCurate = onCurate,
                enabled = onCurate != null || LocalModMenu.current?.wants(forMods) == true,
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
    canCurate: Boolean,
    onCurate: (() -> Unit)?,
    enabled: Boolean,
    forMods: ModSubject.Songs?
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        HapticIconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(Icons.Filled.MoreVert, stringResource(CoreCommonR.string.cd_more_actions))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onCurate != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(AppR.string.song_completion_choose_title)) },
                    leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                    enabled = canCurate,
                    onClick = {
                        expanded = false
                        onCurate()
                    }
                )
            }
            ModMenuItems(forMods) { expanded = false }
        }
    }
}
