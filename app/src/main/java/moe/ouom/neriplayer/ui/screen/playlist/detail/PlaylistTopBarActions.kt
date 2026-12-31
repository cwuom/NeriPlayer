package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticIconButton

@Composable
internal fun PlaylistDownloadAction(tint: Color, showDownloads: Boolean, onOpenDownloads: () -> Unit) {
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
