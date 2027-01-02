package moe.ouom.neriplayer.ui.screen.tab.settings.cards

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.playlist.prepare.PrepareQueuePreview
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.VocalSeparationModels
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingPageLinkRow
import moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics.SettingsLyricWordAlignmentItem
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.AutoPrepareSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.component.playback.TrackInsightSettings
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsHighlightTarget

internal val AiCards: Map<SettingsCard, SettingsCardContent> = mapOf(
    SettingsCard.AiPrepare to {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.song_prepare_title),
            description = stringResource(CoreCommonR.string.settings_card_ai_prepare_desc),
            modifier = Modifier.settingsHighlightTarget("manual:song_prepare_queue")
        )
        PrepareQueuePreview()
        AutoPrepareSettings()
        SettingPageLinkRow(SettingsPage.SpatialAudio)
    },
    SettingsCard.AiWordAlignment to {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_card_ai_word_alignment),
            description = stringResource(CoreCommonR.string.settings_card_ai_word_alignment_desc)
        )
        SettingsLyricWordAlignmentItem()
    },
    SettingsCard.AiVocalSeparation to {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_card_ai_vocal_separation),
            description = stringResource(CoreCommonR.string.settings_card_ai_vocal_separation_desc),
            modifier = Modifier.settingsHighlightTarget("setting:karaoke_settings")
        )
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            VocalSeparationModels()
        }
    },
    SettingsCard.AiSongAnalysis to {
        MiuixSettingsSectionIntro(
            title = stringResource(CoreCommonR.string.settings_card_ai_song_analysis),
            description = stringResource(CoreCommonR.string.settings_card_ai_song_analysis_desc)
        )
        TrackInsightSettings()
    }
)
