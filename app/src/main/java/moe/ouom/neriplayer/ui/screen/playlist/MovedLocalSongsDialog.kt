package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.local.playlist.MovedLocalSongsNotice
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

/** 升级后第一次打开「已下载的歌曲」时，告诉用户原来手动添加的歌曲去哪了 */
@Composable
internal fun MovedLocalSongsDialog(notice: MovedLocalSongsNotice) {
    val movedSongCount by notice.movedSongCount.collectAsStateWithLifecycle()
    if (movedSongCount <= 0) return
    AlertDialog(
        onDismissRequest = notice::dismiss,
        title = { Text(stringResource(AppR.string.moved_local_songs_title)) },
        text = { DialogMessage(pluralStringResource(AppR.plurals.moved_local_songs_message, movedSongCount, movedSongCount)) },
        confirmButton = {
            HapticTextButton(onClick = notice::dismiss) { Text(stringResource(AppR.string.moved_local_songs_confirm)) }
        }
    )
}
