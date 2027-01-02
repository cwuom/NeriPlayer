package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.HeadFitSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.HeadphoneCalibrationSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.SpatialAppRenderSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.SpatialAudioSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.SpatialPlacementSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.SpatialStrengthSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard

internal val SpatialCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.SpatialSwitch to {
        SpatialAudioSettings()
        SpatialAppRenderSetting()
        HeadFitSetting()
    },
    SettingsCard.SpatialHeadphones to { HeadphoneCalibrationSettings() },
    SettingsCard.SpatialPlacement to { SpatialPlacementSettings() },
    SettingsCard.SpatialStrength to { SpatialStrengthSettings() }
)
