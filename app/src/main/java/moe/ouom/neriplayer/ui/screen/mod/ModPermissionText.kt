package moe.ouom.neriplayer.ui.screen.mod

import androidx.annotation.StringRes
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk
import moe.ouom.neriplayer.mod.manifest.NetworkRule

internal class ModPermissionText(@param:StringRes val title: Int, @param:StringRes val description: Int)

/** [hosts] 只影响联网这一项的说明，不关心细节的地方可以不传 */
internal fun modPermissionText(permission: ModPermission, hosts: List<String>? = null): ModPermissionText = when (permission) {
    ModPermission.Network -> text(CoreCommonR.string.mod_permission_network, when {
        hosts?.isEmpty() == true -> CoreCommonR.string.mod_permission_network_desc_server
        hosts != null && NetworkRule.ANY in hosts -> CoreCommonR.string.mod_permission_network_desc_any
        else -> CoreCommonR.string.mod_permission_network_desc
    })
    ModPermission.LocalNetwork -> text(CoreCommonR.string.mod_permission_lan, CoreCommonR.string.mod_permission_lan_desc)
    ModPermission.Storage -> text(CoreCommonR.string.mod_permission_storage, CoreCommonR.string.mod_permission_storage_desc)
    ModPermission.Source -> text(CoreCommonR.string.mod_permission_source, CoreCommonR.string.mod_permission_source_desc)
    ModPermission.Account -> text(CoreCommonR.string.mod_permission_account, CoreCommonR.string.mod_permission_account_desc)
    ModPermission.PlayerRead ->
        text(CoreCommonR.string.mod_permission_player_read, CoreCommonR.string.mod_permission_player_read_desc)
    ModPermission.AudioRead ->
        text(CoreCommonR.string.mod_permission_audio_read, CoreCommonR.string.mod_permission_audio_read_desc)
    ModPermission.PlayerControl ->
        text(CoreCommonR.string.mod_permission_player_control, CoreCommonR.string.mod_permission_player_control_desc)
    ModPermission.PlaybackModify ->
        text(CoreCommonR.string.mod_permission_playback, CoreCommonR.string.mod_permission_playback_desc)
    ModPermission.AudioEffects -> text(CoreCommonR.string.mod_permission_audio, CoreCommonR.string.mod_permission_audio_desc)
    ModPermission.LyricsModify -> text(CoreCommonR.string.mod_permission_lyrics, CoreCommonR.string.mod_permission_lyrics_desc)
    ModPermission.SearchModify -> text(CoreCommonR.string.mod_permission_search, CoreCommonR.string.mod_permission_search_desc)
    ModPermission.ListsModify -> text(CoreCommonR.string.mod_permission_lists, CoreCommonR.string.mod_permission_lists_desc)
    ModPermission.MetadataModify ->
        text(CoreCommonR.string.mod_permission_metadata, CoreCommonR.string.mod_permission_metadata_desc)
    ModPermission.Downloads -> text(CoreCommonR.string.mod_permission_downloads, CoreCommonR.string.mod_permission_downloads_desc)
    ModPermission.LibraryRead ->
        text(CoreCommonR.string.mod_permission_library_read, CoreCommonR.string.mod_permission_library_read_desc)
    ModPermission.LibraryWrite ->
        text(CoreCommonR.string.mod_permission_library_write, CoreCommonR.string.mod_permission_library_write_desc)
    ModPermission.PlatformRead ->
        text(CoreCommonR.string.mod_permission_platform_read, CoreCommonR.string.mod_permission_platform_read_desc)
    ModPermission.PlatformWrite ->
        text(CoreCommonR.string.mod_permission_platform_write, CoreCommonR.string.mod_permission_platform_write_desc)
    ModPermission.Server -> text(CoreCommonR.string.mod_permission_server, CoreCommonR.string.mod_permission_server_desc)
    ModPermission.LanServer -> text(CoreCommonR.string.mod_permission_server_lan, CoreCommonR.string.mod_permission_server_lan_desc)
    ModPermission.Menu -> text(CoreCommonR.string.mod_permission_menu, CoreCommonR.string.mod_permission_menu_desc)
    ModPermission.Toast -> text(CoreCommonR.string.mod_permission_toast, CoreCommonR.string.mod_permission_toast_desc)
    ModPermission.Dialog -> text(CoreCommonR.string.mod_permission_dialog, CoreCommonR.string.mod_permission_dialog_desc)
    ModPermission.Share -> text(CoreCommonR.string.mod_permission_share, CoreCommonR.string.mod_permission_share_desc)
    ModPermission.Background ->
        text(CoreCommonR.string.mod_permission_background, CoreCommonR.string.mod_permission_background_desc)
    ModPermission.Effect -> text(CoreCommonR.string.mod_permission_effect, CoreCommonR.string.mod_permission_effect_desc)
    ModPermission.Icon -> text(CoreCommonR.string.mod_permission_icon, CoreCommonR.string.mod_permission_icon_desc)
    ModPermission.Theme -> text(CoreCommonR.string.mod_permission_theme, CoreCommonR.string.mod_permission_theme_desc)
    ModPermission.Text -> text(CoreCommonR.string.mod_permission_text, CoreCommonR.string.mod_permission_text_desc)
    ModPermission.HistoryRead ->
        text(CoreCommonR.string.mod_permission_history_read, CoreCommonR.string.mod_permission_history_read_desc)
    ModPermission.DownloadsRead ->
        text(CoreCommonR.string.mod_permission_downloads_read, CoreCommonR.string.mod_permission_downloads_read_desc)
    ModPermission.DownloadsWrite ->
        text(CoreCommonR.string.mod_permission_downloads_write, CoreCommonR.string.mod_permission_downloads_write_desc)
    ModPermission.Vibrate -> text(CoreCommonR.string.mod_permission_vibrate, CoreCommonR.string.mod_permission_vibrate_desc)
    ModPermission.Sound -> text(CoreCommonR.string.mod_permission_sound, CoreCommonR.string.mod_permission_sound_desc)
    ModPermission.Volume -> text(CoreCommonR.string.mod_permission_volume, CoreCommonR.string.mod_permission_volume_desc)
    ModPermission.Device -> text(CoreCommonR.string.mod_permission_device, CoreCommonR.string.mod_permission_device_desc)
    ModPermission.HistoryModify -> text(CoreCommonR.string.mod_permission_history, CoreCommonR.string.mod_permission_history_desc)
    ModPermission.Gesture -> text(CoreCommonR.string.mod_permission_gesture, CoreCommonR.string.mod_permission_gesture_desc)
    ModPermission.Page -> text(CoreCommonR.string.mod_permission_page, CoreCommonR.string.mod_permission_page_desc)
    ModPermission.Bar -> text(CoreCommonR.string.mod_permission_bar, CoreCommonR.string.mod_permission_bar_desc)
    ModPermission.Home -> text(CoreCommonR.string.mod_permission_home, CoreCommonR.string.mod_permission_home_desc)
}

private fun text(@StringRes title: Int, @StringRes description: Int) = ModPermissionText(title, description)

/** 能访问任意网址的联网权限按高风险提示，写明了主机的才算中等 */
internal fun modPermissionRisk(manifest: ModManifest, permission: ModPermission): ModPermissionRisk =
    if (permission == ModPermission.Network && NetworkRule.ANY in manifest.networkHosts) ModPermissionRisk.High
    else permission.risk
