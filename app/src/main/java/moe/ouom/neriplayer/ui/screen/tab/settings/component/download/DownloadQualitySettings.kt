package moe.ouom.neriplayer.ui.screen.tab.settings.component.download

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.autoSettingFlow
import moe.ouom.neriplayer.data.settings.download.normalizeDownloadBiliAudioQuality
import moe.ouom.neriplayer.data.settings.download.normalizeDownloadNeteaseAudioQuality
import moe.ouom.neriplayer.data.settings.download.normalizeDownloadYouTubeAudioQuality
import moe.ouom.neriplayer.data.settings.download.readDownloadFollowPlaybackAudioQualityStartupValue
import moe.ouom.neriplayer.data.settings.download.setDownloadFollowPlaybackAudioQuality
import moe.ouom.neriplayer.data.settings.download.updateDownloadFollowPlaybackAudioQualityStartupValue
import moe.ouom.neriplayer.ksp.annotations.AutoSettingSpec
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecSwitchItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChevron
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityPlatform
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.ModQualityRows
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.QualityOptionsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

internal const val DOWNLOAD_QUALITY_FOLLOW_PLAYBACK_CARD_TEST_TAG =
    "download-quality-follow-playback-card"
internal const val DOWNLOAD_QUALITY_PLATFORM_OPTIONS_TEST_TAG =
    "download-quality-platform-options"

@Composable
internal fun SettingsDownloadQualityContent() {
    val context = LocalContext.current.applicationContext
    val scope = rememberStorageSafeScope()
    val followPlaybackSetting = AutoSettingsSchema.download.downloadFollowPlaybackAudioQuality
    val initialFollowPlaybackQuality = remember(context) {
        readDownloadFollowPlaybackAudioQualityStartupValue(context)
    }
    val followPlaybackQualityFlow = remember(context, followPlaybackSetting) {
        context.autoSettingFlow(followPlaybackSetting)
    }
    val followPlaybackQuality by followPlaybackQualityFlow.collectAsState(
        initial = initialFollowPlaybackQuality
    )

    LaunchedEffect(followPlaybackQualityFlow, context) {
        followPlaybackQualityFlow.collect { followsPlaybackQuality ->
            updateDownloadFollowPlaybackAudioQualityStartupValue(
                context = context,
                followsPlaybackQuality = followsPlaybackQuality
            )
        }
    }

    Column(Modifier.fillMaxWidth().testTag(DOWNLOAD_QUALITY_FOLLOW_PLAYBACK_CARD_TEST_TAG)) {
        AskDownloadQualitySwitch {
            AutoSettingSpecSwitchItem(
                setting = followPlaybackSetting,
                checked = followPlaybackQuality,
                onCheckedChange = { followsPlaybackQuality ->
                    scope.launch {
                        setDownloadFollowPlaybackAudioQuality(
                            context = context,
                            followsPlaybackQuality = followsPlaybackQuality
                        )
                    }
                }
            )

            LazyAnimatedVisibility(visible = !followPlaybackQuality) {
                Column(Modifier.testTag(DOWNLOAD_QUALITY_PLATFORM_OPTIONS_TEST_TAG)) {
                    DownloadQualityRows()
                    ModQualityRows(ModQualityUse.Download)
                }
            }
        }
    }
}

/** 下载前会问音质时，[storedQuality] 那几行用不上，收起来 */
@Composable
private fun AskDownloadQualitySwitch(storedQuality: @Composable () -> Unit) {
    val setting = AutoSettingsSchema.download.downloadAskAudioQuality
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val asks by remember(repository) { repository.flow(setting) }.collectAsState(initial = null)
    AutoSettingSpecSwitchItem(
        setting = setting,
        checked = asks == true,
        onCheckedChange = { ask -> scope.launch { repository.set(setting, ask) } },
        modifier = storedQualityHighlight(hidden = asks == true)
    )
    // 刚读到设置时直接就位，只有用户拨开关才有动画
    key(asks != null) {
        LazyAnimatedVisibility(visible = asks != true) { Column { storedQuality() } }
    }
}

/** 从搜索找过来时，收起来的那几项落到开关上 */
@Composable
private fun storedQualityHighlight(hidden: Boolean): Modifier = if (hidden) {
    Modifier.settingsHighlightTarget("setting:${AutoSettingsSchema.download.downloadFollowPlaybackAudioQuality.key}")
} else {
    Modifier
}

/** The level to download each platform in, for people who do not want the one they listen in. */
@Composable
private fun DownloadQualityRows() {
    val repository = rememberAutoSettingSpecRepository()
    val scope = rememberStorageSafeScope()
    val choices = remember {
        val schema = AutoSettingsSchema.download
        listOf(
            DownloadQualityChoice(
                AudioQualityPlatform.Netease, schema.downloadNeteaseAudioQuality, ::normalizeDownloadNeteaseAudioQuality
            ),
            DownloadQualityChoice(
                AudioQualityPlatform.YouTube, schema.downloadYouTubeAudioQuality, ::normalizeDownloadYouTubeAudioQuality
            ),
            DownloadQualityChoice(
                AudioQualityPlatform.Bilibili, schema.downloadBiliAudioQuality, ::normalizeDownloadBiliAudioQuality
            )
        )
    }
    choices.forEach { choice ->
        val stored by remember(repository, choice) { repository.flow(choice.setting) }
            .collectAsState(initial = choice.setting.defaultValue)
        DownloadQualityRow(choice, level = choice.normalize(stored)) { level ->
            scope.launch { repository.set(choice.setting, level) }
        }
    }
}

private class DownloadQualityChoice(
    val platform: AudioQualityPlatform,
    val setting: AutoSettingSpec<String>,
    val normalize: (String) -> String
)

@Composable
private fun DownloadQualityRow(choice: DownloadQualityChoice, level: String, onChange: (String) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val label = stringResource(choice.platform.options.first { it.first == level }.second)
    AutoSettingSpecListItem(
        setting = choice.setting,
        supportingContent = { Text(label) },
        trailingContent = { SettingChevron() },
        onClick = { choosing = true }
    )
    if (!choosing) return
    QualityOptionsDialog(
        title = stringResource(choice.setting.titleRes),
        selectedValue = level,
        options = choice.platform.options.map { (value, name) -> value to stringResource(name) },
        onDismiss = { choosing = false },
        onSelect = { value ->
            choosing = false
            onChange(value)
        }
    )
}
