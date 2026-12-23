package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.ui.screen.tab.settings.component.LazyAnimatedVisibility
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityChoice
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityPlatform
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AudioQualityRows
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.ModQualityRows
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.YouTubePlaybackSourceSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.usb.UsbExclusiveSettingsSection
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.playback.rememberSettingsQualityPresentation
import moe.ouom.neriplayer.ui.settings.AutoSettingsSwitchItems

internal val AudioQualityCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.QualityDefault to { DefaultQualityCard(it) },
    SettingsCard.QualityMobileData to { MobileDataQualityCard(it) },
    SettingsCard.QualitySource to { SourceCard(it) }
)

internal val UsbExclusiveCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.UsbExclusiveDevice to { context ->
        AutoSettingsSwitchItems(context.preferences, context.scope, AutoSettingsKeys.USB_DEVICE_ATTACH_HANDLING_ENABLED)
    }
)

@Composable
private fun rememberQualityLabels(context: SettingsCardContext) = context.bindings.state.playback.let { state ->
    rememberSettingsQualityPresentation(
        context = LocalContext.current,
        neteaseValue = state.defaultAudioQuality.preferredQuality,
        youtubeValue = state.defaultAudioQuality.youtubePreferredQuality,
        biliValue = state.defaultAudioQuality.biliPreferredQuality,
        mobileNeteaseValue = state.mobileAudioQuality.mobileDataNeteaseAudioQuality,
        mobileYouTubeValue = state.mobileAudioQuality.mobileDataYouTubeAudioQuality,
        mobileBiliValue = state.mobileAudioQuality.mobileDataBiliAudioQuality
    )
}

@Composable
private fun DefaultQualityCard(context: SettingsCardContext) {
    val state = context.bindings.state.playback.defaultAudioQuality
    val actions = context.bindings.qualityActions
    val labels = rememberQualityLabels(context)
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_quality_default),
        description = stringResource(CoreCommonR.string.settings_card_quality_default_desc)
    )
    AudioQualityRows(
        AudioQualityChoice(
            AudioQualityPlatform.Netease, AutoSettingsKeys.AUDIO_QUALITY,
            state.preferredQuality, labels.neteaseLabel, actions.onQualityChange
        ),
        AudioQualityChoice(
            AudioQualityPlatform.YouTube, AutoSettingsKeys.YOUTUBE_AUDIO_QUALITY,
            state.youtubePreferredQuality, labels.youtubeLabel, actions.onYouTubeQualityChange
        ),
        AudioQualityChoice(
            AudioQualityPlatform.Bilibili, AutoSettingsKeys.BILI_AUDIO_QUALITY,
            state.biliPreferredQuality, labels.biliLabel, actions.onBiliQualityChange
        ),
        international = context.bindings.state.other.internationalizationEnabled
    )
    ModQualityRows(ModQualityUse.Stream)
}

@Composable
private fun MobileDataQualityCard(context: SettingsCardContext) {
    val followsDefault = context.bindings.state.playback.defaultAudioQuality.mobileDataFollowDefaultAudioQuality
    val actions = context.bindings.qualityActions
    val labels = rememberQualityLabels(context)
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_quality_mobile),
        description = stringResource(CoreCommonR.string.settings_card_quality_mobile_desc)
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.MOBILE_DATA_FOLLOW_DEFAULT_AUDIO_QUALITY,
        checked = followsDefault,
        onCheckedChange = actions.onMobileDataFollowDefaultAudioQualityChange,
        icon = Icons.Outlined.Analytics
    )
    LazyAnimatedVisibility(visible = !followsDefault) { Column {
        AudioQualityRows(
            AudioQualityChoice(
                AudioQualityPlatform.Netease, AutoSettingsKeys.MOBILE_DATA_NETEASE_AUDIO_QUALITY,
                labels.mobileNeteaseValue, labels.mobileNeteaseLabel, actions.onMobileDataNeteaseAudioQualityChange
            ),
            AudioQualityChoice(
                AudioQualityPlatform.YouTube, AutoSettingsKeys.MOBILE_DATA_YOUTUBE_AUDIO_QUALITY,
                labels.mobileYouTubeValue, labels.mobileYouTubeLabel, actions.onMobileDataYouTubeAudioQualityChange
            ),
            AudioQualityChoice(
                AudioQualityPlatform.Bilibili, AutoSettingsKeys.MOBILE_DATA_BILI_AUDIO_QUALITY,
                labels.mobileBiliValue, labels.mobileBiliLabel, actions.onMobileDataBiliAudioQualityChange
            ),
            international = context.bindings.state.other.internationalizationEnabled
        )
        ModQualityRows(ModQualityUse.Cellular)
    } }
}

@Composable
private fun SourceCard(context: SettingsCardContext) {
    val sources = context.bindings.state.playback.playbackSources
    val actions = context.bindings.playbackActions
    MiuixSettingsSectionIntro(
        title = stringResource(CoreCommonR.string.settings_card_quality_source),
        description = stringResource(CoreCommonR.string.settings_card_quality_source_desc)
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.NETEASE_LOCAL_SOURCE_FALLBACK,
        checked = sources.neteaseLocalSourceFallback,
        onCheckedChange = actions.onNeteaseLocalSourceFallbackChange,
        icon = Icons.Outlined.LibraryMusic
    )
    SettingSwitchRow(
        key = AutoSettingsKeys.NETEASE_AUTO_SOURCE_SWITCH,
        checked = sources.neteaseAutoSourceSwitch,
        onCheckedChange = actions.onNeteaseAutoSourceSwitchChange,
        icon = Icons.Outlined.SwapHoriz
    )
    YouTubePlaybackSourceSetting(repository = context.bindings.repository)
}

/** The page's own controls; the card after them only holds what is left in [UsbExclusiveCards]. */
@Composable
internal fun UsbExclusivePlaybackSettings(context: SettingsCardContext, modifier: Modifier = Modifier) {
    val bindings = context.bindings
    val usb = bindings.usbActions
    val floatingKeepAlive by bindings.repository.usbExclusiveFloatingKeepAliveFlow.collectAsState(initial = false)
    UsbExclusiveSettingsSection(
        usbExclusivePlayback = bindings.state.playback.playbackOutput.usbExclusivePlayback,
        onUsbExclusivePlaybackChange = bindings.playbackActions.onUsbExclusivePlaybackChange,
        preferences = bindings.state.playback.usbExclusivePreferences,
        onDeviceKeyChange = usb.onDeviceKeyChange,
        onSampleRateModeChange = usb.onSampleRateModeChange,
        onBitDepthModeChange = usb.onBitDepthModeChange,
        onBitPerfectChange = usb.onBitPerfectChange,
        onBufferProfileChange = usb.onBufferProfileChange,
        onUnsupportedFormatPolicyChange = usb.onUnsupportedFormatPolicyChange,
        onSampleRateCompatibilityChange = usb.onSampleRateCompatibilityChange,
        onBitDepthCompatibilityChange = usb.onBitDepthCompatibilityChange,
        onChannelCompatibilityChange = usb.onChannelCompatibilityChange,
        onForegroundBufferMsChange = usb.onForegroundBufferMsChange,
        onBackgroundBufferMsChange = usb.onBackgroundBufferMsChange,
        onVolumeRiskThresholdDbfsChange = usb.onVolumeRiskThresholdDbfsChange,
        floatingKeepAliveEnabled = floatingKeepAlive,
        onFloatingKeepAliveChange = { enabled ->
            context.scope.launch { bindings.repository.setUsbExclusiveFloatingKeepAlive(enabled) }
        },
        modifier = modifier
    )
}
