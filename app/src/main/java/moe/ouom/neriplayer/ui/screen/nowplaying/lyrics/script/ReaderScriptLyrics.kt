package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.script

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.lyrics.script.ReaderLyricScript
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.lyrics.script.ChineseScriptConverter
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LoadedLyricsState
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LyricRowHint
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LyricSettingRow
import moe.ouom.neriplayer.ui.settings.rememberUnavailableSettingKeys
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.common.R as CoreCommonR

@Composable
internal fun rememberReaderScriptLyrics(
    source: LoadedLyricsState,
    converters: StateFlow<ChineseScriptConverter?> = ReaderLyricScript.converter
): LoadedLyricsState {
    val converter by converters.collectAsStateWithLifecycle()
    return remember(source, converter) { converter?.let(source::inScript) ?: source }
}

@Composable
internal fun LyricChineseConversionToggle(repository: SettingsRepository = AppContainer.settingsRepo) {
    val setting = AutoSettingsSchema.display.lyricChineseConversionEnabled
    if (setting.key in rememberUnavailableSettingKeys()) return
    val scope = rememberStorageSafeScope()
    val enabled by remember(repository) { repository.settingFlow(setting) }
        .collectAsStateWithLifecycle(initialValue = remember { ReaderLyricScript.converter.value != null })
    LyricSettingRow(
        title = stringResource(CoreCommonR.string.settings_lyric_chinese_conversion),
        checked = enabled,
        onCheckedChange = { scope.launch { repository.setSetting(setting, it) } }
    ) {
        LyricRowHint(stringResource(CoreCommonR.string.settings_lyric_chinese_conversion_desc))
    }
}
