package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.haptic.HapticIconButton

/**
 * 打开剪贴板导入页的回调，由导航宿主提供。
 * 媒体库页面的参数表已经很长，这个入口不值得再逐层传一个参数；拿不到回调时入口不显示。
 */
internal val LocalOpenPlaylistImport = compositionLocalOf<(() -> Unit)?> { null }

/** 「新建歌单」那一行右侧的两个入口：剪贴板导入、歌单操作记录 */
@Composable
internal fun LocalPlaylistCreateRowActions(enabled: Boolean, onOpenHistory: () -> Unit) {
    val openImport = LocalOpenPlaylistImport.current
    Row {
        if (openImport != null) {
            HapticIconButton(onClick = openImport, enabled = enabled) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = stringResource(AppR.string.playlist_import_entry)
                )
            }
        }
        // 全部本地歌单的操作记录放在这里，已删除的歌单也能找回
        HapticIconButton(onClick = onOpenHistory, enabled = enabled) {
            Icon(
                imageVector = Icons.Outlined.History,
                contentDescription = stringResource(AppR.string.playlist_history_open)
            )
        }
    }
}
