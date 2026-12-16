package moe.ouom.neriplayer.ui.screen.tab.settings.page

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.ZoomInMap
import androidx.compose.ui.graphics.vector.ImageVector
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon

internal fun AutoSettingIcon.toSettingsPageIcon(fallbackIcon: ImageVector): ImageVector {
    return when (this) {
        AutoSettingIcon.Audiotrack -> Icons.Filled.Audiotrack
        AutoSettingIcon.Analytics -> Icons.Outlined.Analytics
        AutoSettingIcon.Bolt -> Icons.Outlined.Bolt
        AutoSettingIcon.Download -> Icons.Outlined.Download
        AutoSettingIcon.FormatSize -> Icons.Outlined.FormatSize
        AutoSettingIcon.Info -> Icons.Outlined.Info
        AutoSettingIcon.Layers -> Icons.Outlined.Layers
        AutoSettingIcon.Palette -> Icons.Outlined.Palette
        AutoSettingIcon.PlaylistPlay -> Icons.AutoMirrored.Outlined.PlaylistPlay
        AutoSettingIcon.Public -> Icons.Outlined.Public
        AutoSettingIcon.RecordVoiceOver -> Icons.Outlined.RecordVoiceOver
        AutoSettingIcon.Router -> Icons.Outlined.Router
        AutoSettingIcon.Share -> Icons.Outlined.Share
        AutoSettingIcon.Settings -> Icons.Outlined.Settings
        AutoSettingIcon.Storage -> Icons.Outlined.Storage
        AutoSettingIcon.Subtitles -> Icons.Outlined.Subtitles
        AutoSettingIcon.Sync -> Icons.Outlined.Sync
        AutoSettingIcon.SystemUpdate -> Icons.Outlined.SystemUpdate
        AutoSettingIcon.Tab -> Icons.Outlined.Tab
        AutoSettingIcon.Translate -> Icons.Outlined.Translate
        AutoSettingIcon.Tune -> Icons.Outlined.Tune
        AutoSettingIcon.Usb -> Icons.Outlined.Usb
        AutoSettingIcon.ZoomInMap -> Icons.Outlined.ZoomInMap
        else -> fallbackIcon
    }
}
