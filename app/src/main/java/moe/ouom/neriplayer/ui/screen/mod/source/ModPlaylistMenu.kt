package moe.ouom.neriplayer.ui.screen.mod.source

import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 一个歌单能做的事。做不了的不出现在菜单里 */
internal class ModPlaylistActions(val share: Boolean, val rename: Boolean, val delete: Boolean) {
    companion object {
        fun of(playlist: ModPlaylist, mods: AppMods) = ModPlaylistActions(
            share = mods.sources.links.canLink(ModTarget.of(playlist)),
            rename = mods.playlists.edits.canRename(playlist), delete = mods.playlists.edits.canDelete(playlist)
        )
    }
}

/** 接在歌单页菜单的最后 */
@Composable
internal fun ModPlaylistMenuItems(
    actions: ModPlaylistActions, close: () -> Unit, onShare: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit
) {
    if (actions.share) ModShareItem(close, onShare)
    if (actions.rename) MenuItem(CoreCommonR.string.local_playlist_rename, Icons.Outlined.Edit, close, onRename)
    if (actions.delete) MenuItem(CoreCommonR.string.local_playlist_delete, Icons.Outlined.Delete, close, onDelete)
}

@Composable
internal fun ModShareItem(close: () -> Unit, onShare: () -> Unit) = MenuItem(CoreCommonR.string.action_share, Icons.Outlined.Share, close, onShare)

@Composable
private fun MenuItem(title: Int, icon: ImageVector, close: () -> Unit, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(stringResource(title)) },
    leadingIcon = { Icon(icon, null) },
    onClick = {
        close()
        onClick()
    }
)

/** 歌手页没有菜单，分享直接放在标题栏上。平台给不出网址时不画 */
@Composable
internal fun ModShareButton(target: ModTarget, mods: AppMods = AppContainer.mods) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (mods.sources.links.canLink(target)) HapticIconButton({ shareModTarget(context, scope, mods, target) }) {
        Icon(Icons.Outlined.Share, stringResource(CoreCommonR.string.action_share))
    }
}

/** 分享模组平台的歌单、专辑或歌手。问不到网址时只分享名字 */
internal fun shareModTarget(context: Context, scope: CoroutineScope, mods: AppMods, target: ModTarget) {
    scope.launch {
        val text = listOfNotNull(target.title, mods.sources.linkOf(target)).joinToString("\n")
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivityOrShowUnavailable(Intent.createChooser(intent, null))
    }
}

/** 平台上删掉就找不回来了，不像本地歌单那样能撤销 */
@Composable
internal fun ModPlaylistDeletionDialog(title: String, onDismiss: () -> Unit, onDelete: () -> Unit) = OriginalAppText {
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.mod_playlist_delete, title)) },
        text = { DialogMessage(stringResource(CoreCommonR.string.mod_playlist_remove_note)) },
        confirmButton = {
            MiuixSettingsButton(onClick = {
                onDismiss()
                onDelete()
            }) { Text(stringResource(CoreCommonR.string.action_delete)) }
        },
        dismissButton = { MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) } }
    )
}
