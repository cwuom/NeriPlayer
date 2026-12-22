package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.playlist.completion.PlaylistCurationEntry

/** 各个歌单顶栏都有的两个入口：整理歌曲信息，和有下载任务时的下载管理 */
@Composable
internal fun PlaylistToolActions(songs: List<SongItem>, tint: Color, showDownloads: Boolean, onOpenDownloads: () -> Unit) {
    PlaylistCurationEntry(songs, tint)
    if (showDownloads) {
        HapticIconButton(onClick = onOpenDownloads) {
            Icon(
                Icons.Outlined.Download,
                contentDescription = stringResource(CoreCommonR.string.cd_download_manager),
                tint = tint
            )
        }
    }
}
