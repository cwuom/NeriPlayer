package moe.ouom.neriplayer.ui.screen.tab.settings.page

import androidx.compose.ui.graphics.vector.ImageVector
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ui.settings.autoSettingsIconVector

private val SettingsPageIcons = setOf(
    AutoSettingIcon.Audiotrack,
    AutoSettingIcon.Analytics,
    AutoSettingIcon.Bolt,
    AutoSettingIcon.Download,
    AutoSettingIcon.FormatSize,
    AutoSettingIcon.Info,
    AutoSettingIcon.Layers,
    AutoSettingIcon.Palette,
    AutoSettingIcon.PlaylistPlay,
    AutoSettingIcon.Public,
    AutoSettingIcon.RecordVoiceOver,
    AutoSettingIcon.Router,
    AutoSettingIcon.Share,
    AutoSettingIcon.Settings,
    AutoSettingIcon.Storage,
    AutoSettingIcon.Subtitles,
    AutoSettingIcon.Sync,
    AutoSettingIcon.SystemUpdate,
    AutoSettingIcon.Tab,
    AutoSettingIcon.Translate,
    AutoSettingIcon.Tune,
    AutoSettingIcon.Usb,
    AutoSettingIcon.ZoomInMap
)

internal fun AutoSettingIcon.toSettingsPageIcon(fallbackIcon: ImageVector): ImageVector {
    if (this !in SettingsPageIcons) return fallbackIcon
    return autoSettingsIconVector(this) ?: fallbackIcon
}
