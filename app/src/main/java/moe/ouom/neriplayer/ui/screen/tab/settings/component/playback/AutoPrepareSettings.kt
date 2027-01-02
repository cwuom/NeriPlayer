package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.prepare.SongPreparation
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricAlignController
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 充电并连着 Wi-Fi 时自动预处理的开关 */
@Composable
internal fun AutoPrepareSettings() {
    val repository = rememberAutoSettingSpecRepository()
    val playback = AutoSettingsSchema.playback
    val enabled by remember(repository) { repository.flow(playback.autoPrepareSongsEnabled) }
        .collectAsState(playback.autoPrepareSongsEnabled.defaultValue)
    val chorus by remember(repository) { repository.flow(playback.trackChorusEnabled) }.collectAsState(playback.trackChorusEnabled.defaultValue)
    val mood by remember(repository) { repository.flow(playback.trackMoodEnabled) }.collectAsState(playback.trackMoodEnabled.defaultValue)
    val alignment by rememberLyricAlignController()
    val setup by produceState(LyricAlignSetup(), alignment) { alignment?.state?.collect { value = it } }
    val prepared by remember { SongPreparation.automaticallyPrepared().flowOn(Dispatchers.IO) }.collectAsStateWithLifecycle(0)
    val scope = rememberStorageSafeScope()
    val change: (Boolean) -> Unit = { scope.launch { repository.set(playback.autoPrepareSongsEnabled, it) } }
    AutoSettingSpecListItem(
        setting = playback.autoPrepareSongsEnabled,
        supportingContent = { AutoPrepareStatus(enabled, nothingToDo = !chorus && !mood && !setup.ready, prepared) },
        trailingContent = { MiuixSettingsSwitch(checked = enabled, onCheckedChange = change) },
        onClick = { change(!enabled) }
    )
}

@Composable
internal fun AutoPrepareStatus(enabled: Boolean, nothingToDo: Boolean, prepared: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(CoreCommonR.string.settings_auto_prepare_desc))
        when {
            enabled && nothingToDo -> Text(stringResource(CoreCommonR.string.settings_auto_prepare_nothing))
            prepared > 0 -> Text(stringResource(CoreCommonR.string.settings_auto_prepare_count, prepared))
        }
    }
}
