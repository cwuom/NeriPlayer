package moe.ouom.neriplayer.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.outlined.AdsClick
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BluetoothAudio
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Brightness4
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Error
import androidx.compose.material.icons.outlined.FormatLineSpacing
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.ZoomInMap
import moe.ouom.neriplayer.ksp.annotations.AutoSettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.page.toSettingsPageIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AutoSettingsIconTest {
    private val pageIcons = mapOf(
        AutoSettingIcon.Analytics to Icons.Outlined.Analytics,
        AutoSettingIcon.Audiotrack to Icons.Filled.Audiotrack,
        AutoSettingIcon.Bolt to Icons.Outlined.Bolt,
        AutoSettingIcon.Download to Icons.Outlined.Download,
        AutoSettingIcon.FormatSize to Icons.Outlined.FormatSize,
        AutoSettingIcon.Info to Icons.Outlined.Info,
        AutoSettingIcon.Layers to Icons.Outlined.Layers,
        AutoSettingIcon.Palette to Icons.Outlined.Palette,
        AutoSettingIcon.PlaylistPlay to Icons.AutoMirrored.Outlined.PlaylistPlay,
        AutoSettingIcon.Public to Icons.Outlined.Public,
        AutoSettingIcon.RecordVoiceOver to Icons.Outlined.RecordVoiceOver,
        AutoSettingIcon.Router to Icons.Outlined.Router,
        AutoSettingIcon.Share to Icons.Outlined.Share,
        AutoSettingIcon.Settings to Icons.Outlined.Settings,
        AutoSettingIcon.Storage to Icons.Outlined.Storage,
        AutoSettingIcon.Subtitles to Icons.Outlined.Subtitles,
        AutoSettingIcon.Sync to Icons.Outlined.Sync,
        AutoSettingIcon.SystemUpdate to Icons.Outlined.SystemUpdate,
        AutoSettingIcon.Tab to Icons.Outlined.Tab,
        AutoSettingIcon.Translate to Icons.Outlined.Translate,
        AutoSettingIcon.Tune to Icons.Outlined.Tune,
        AutoSettingIcon.Usb to Icons.Outlined.Usb,
        AutoSettingIcon.ZoomInMap to Icons.Outlined.ZoomInMap
    )

    private val listIcons = pageIcons + mapOf(
        AutoSettingIcon.None to null,
        AutoSettingIcon.AccountCircle to Icons.Filled.AccountCircle,
        AutoSettingIcon.AdsClick to Icons.Outlined.AdsClick,
        AutoSettingIcon.AutoAwesome to Icons.Outlined.AutoAwesome,
        AutoSettingIcon.BlurOn to Icons.Outlined.BlurOn,
        AutoSettingIcon.BluetoothAudio to Icons.Outlined.BluetoothAudio,
        AutoSettingIcon.Brightness4 to Icons.Outlined.Brightness4,
        AutoSettingIcon.Cloud to Icons.Outlined.Cloud,
        AutoSettingIcon.Colorize to Icons.Outlined.Colorize,
        AutoSettingIcon.Error to Icons.Outlined.Error,
        AutoSettingIcon.FormatLineSpacing to Icons.Outlined.FormatLineSpacing,
        AutoSettingIcon.Home to Icons.Outlined.Home,
        AutoSettingIcon.Keyboard to Icons.Outlined.Keyboard,
        AutoSettingIcon.LibraryMusic to Icons.Outlined.LibraryMusic,
        AutoSettingIcon.PlaylistFavorite to SettingSymbols.PlaylistFavorite,
        AutoSettingIcon.Wallpaper to Icons.Outlined.Wallpaper
    )

    @Test
    fun listIconsKeepTheOriginalVectorForEverySettingIcon() {
        assertEquals(AutoSettingIcon.entries.toSet(), listIcons.keys)
        for (icon in AutoSettingIcon.entries) {
            assertSame(icon.name, listIcons.getValue(icon), autoSettingsIconVector(icon))
        }
    }

    @Test
    fun pageIconsKeepTheOriginalSubsetAndUseTheSuppliedFallbackOtherwise() {
        val fallback = Icons.Outlined.Album
        for (icon in AutoSettingIcon.entries) {
            assertSame(icon.name, pageIcons[icon] ?: fallback, icon.toSettingsPageIcon(fallback))
        }
    }
}
