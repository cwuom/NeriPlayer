package moe.ouom.neriplayer.ui.tv.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvPane
import moe.ouom.neriplayer.ui.tv.component.TvSplitPage
import moe.ouom.neriplayer.ui.tv.mod.TvModRows

private enum class TvSettingsSection(@param:StringRes val labelRes: Int, val icon: ImageVector) {
    Accounts(CoreCommonR.string.settings_page_accounts, Icons.Rounded.AccountCircle),
    Mods(CoreCommonR.string.mod_page_title, Icons.Rounded.Extension),
    Playback(CoreCommonR.string.settings_playback, Icons.Rounded.PlayCircle),
    Quality(AppR.string.tv_settings_quality, Icons.Rounded.HighQuality),
    Lyrics(CoreCommonR.string.settings_page_lyrics, Icons.Rounded.Lyrics),
    Home(CoreCommonR.string.settings_page_home_start, Icons.Rounded.Home),
    Storage(CoreCommonR.string.settings_storage_cache, Icons.Rounded.Storage),
    Sync(CoreCommonR.string.sync_title, Icons.Rounded.Sync),
    Network(CoreCommonR.string.settings_network, Icons.Rounded.Public),
    Interface(AppR.string.tv_settings_interface, Icons.Rounded.Palette),
    About(CoreCommonR.string.settings_about, Icons.Rounded.Info)
}

/** 电视和车机的设置：左边选分类，右边直接改，最多再开一层面板 */
@Composable
internal fun TvSettingsPage() {
    var selected by rememberSaveable { mutableStateOf(TvSettingsSection.Accounts) }
    val panes = TvSettingsSection.entries.map { TvPane(it.name, stringResource(it.labelRes), it.icon) }
    TvSplitPage(panes, selected.name, onSelect = { selected = TvSettingsSection.valueOf(it) }) { start ->
        // 每个分类各记各的滚动位置
        key(selected) { TvSettingsList(start) { TvSettingsRows(selected) } }
    }
}

@Composable
private fun TvSettingsList(start: Dp, rows: @Composable () -> Unit) = Column(
    modifier = Modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(start = start - 8.dp, end = TvMetrics.edge, top = TvMetrics.top, bottom = 40.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp)
) { rows() }

@Composable
private fun TvSettingsRows(section: TvSettingsSection) = when (section) {
    TvSettingsSection.Accounts -> TvAccountRows()
    TvSettingsSection.Mods -> TvModRows()
    TvSettingsSection.Playback -> TvPlaybackRows()
    TvSettingsSection.Quality -> TvQualityRows()
    TvSettingsSection.Lyrics -> TvLyricRows()
    TvSettingsSection.Home -> TvHomeRows()
    TvSettingsSection.Storage -> TvStorageRows()
    TvSettingsSection.Sync -> TvSyncRows()
    TvSettingsSection.Network -> TvNetworkRows()
    TvSettingsSection.Interface -> TvInterfaceRows()
    TvSettingsSection.About -> TvAboutRows()
}
