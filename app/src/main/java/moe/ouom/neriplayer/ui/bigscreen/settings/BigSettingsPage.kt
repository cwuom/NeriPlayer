package moe.ouom.neriplayer.ui.bigscreen.settings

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
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigPane
import moe.ouom.neriplayer.ui.bigscreen.component.BigSplitPage
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModRows

private enum class BigSettingsSection(@param:StringRes val labelRes: Int, val icon: ImageVector) {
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
internal fun BigSettingsPage() {
    var selected by rememberSaveable { mutableStateOf(BigSettingsSection.Accounts) }
    val panes = BigSettingsSection.entries.map { BigPane(it.name, stringResource(it.labelRes), it.icon) }
    BigSplitPage(panes, selected.name, onSelect = { selected = BigSettingsSection.valueOf(it) }) { start ->
        // 每个分类各记各的滚动位置
        key(selected) { BigSettingsList(start) { BigSettingsRows(selected) } }
    }
}

@Composable
private fun BigSettingsList(start: Dp, rows: @Composable () -> Unit) = Column(
    modifier = Modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .padding(start = start - 8.dp, end = BigMetrics.edge, top = BigMetrics.top, bottom = 40.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp)
) { rows() }

@Composable
private fun BigSettingsRows(section: BigSettingsSection) = when (section) {
    BigSettingsSection.Accounts -> BigAccountRows()
    BigSettingsSection.Mods -> BigModRows()
    BigSettingsSection.Playback -> BigPlaybackRows()
    BigSettingsSection.Quality -> BigQualityRows()
    BigSettingsSection.Lyrics -> BigLyricRows()
    BigSettingsSection.Home -> BigHomeRows()
    BigSettingsSection.Storage -> BigStorageRows()
    BigSettingsSection.Sync -> BigSyncRows()
    BigSettingsSection.Network -> BigNetworkRows()
    BigSettingsSection.Interface -> BigInterfaceRows()
    BigSettingsSection.About -> BigAboutRows()
}
