package moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_KUGOU_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LRCLIB_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.ui.settings.route.AppLyricOffsetsSettingsState
import moe.ouom.neriplayer.ui.settings.route.AppLyricSettingsActions

/** One slider per lyric source; a source that is always early or late only has to be set once. */
@Composable
internal fun LyricOffsetSliders(offsets: AppLyricOffsetsSettingsState, actions: AppLyricSettingsActions) {
    LyricsOffsetSliderListItem(
        targetId = "setting:cloud_music_lyric_default_offset_ms",
        title = stringResource(CoreCommonR.string.settings_lyrics_offset_cloud_music),
        description = stringResource(CoreCommonR.string.settings_lyrics_offset_cloud_music_desc),
        offsetMs = offsets.cloudMusicLyricDefaultOffsetMs,
        defaultOffsetMs = DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS,
        onOffsetChange = actions.onCloudMusicLyricDefaultOffsetMsChange
    )
    LyricsOffsetSliderListItem(
        targetId = "setting:qq_music_lyric_default_offset_ms",
        title = stringResource(CoreCommonR.string.settings_lyrics_offset_qq_music),
        description = stringResource(CoreCommonR.string.settings_lyrics_offset_qq_music_desc),
        offsetMs = offsets.qqMusicLyricDefaultOffsetMs,
        defaultOffsetMs = DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS,
        onOffsetChange = actions.onQqMusicLyricDefaultOffsetMsChange
    )
    LyricsOffsetSliderListItem(
        targetId = "setting:kugou_lyric_default_offset_ms",
        title = stringResource(CoreCommonR.string.settings_lyrics_offset_kugou),
        description = stringResource(CoreCommonR.string.settings_lyrics_offset_kugou_desc),
        offsetMs = offsets.kugouLyricDefaultOffsetMs,
        defaultOffsetMs = DEFAULT_KUGOU_LYRIC_OFFSET_MS,
        onOffsetChange = actions.onKugouLyricDefaultOffsetMsChange
    )
    LyricsOffsetSliderListItem(
        targetId = "setting:lrclib_lyric_default_offset_ms",
        title = stringResource(CoreCommonR.string.settings_lyrics_offset_lrclib),
        description = stringResource(CoreCommonR.string.settings_lyrics_offset_lrclib_desc),
        offsetMs = offsets.lrclibLyricDefaultOffsetMs,
        defaultOffsetMs = DEFAULT_LRCLIB_LYRIC_OFFSET_MS,
        onOffsetChange = actions.onLrclibLyricDefaultOffsetMsChange
    )
    LyricsOffsetSliderListItem(
        targetId = "setting:amll_ttml_lyric_default_offset_ms",
        title = stringResource(CoreCommonR.string.settings_lyrics_offset_amll_ttml),
        description = stringResource(CoreCommonR.string.settings_lyrics_offset_amll_ttml_desc),
        offsetMs = offsets.amllTtmlLyricDefaultOffsetMs,
        defaultOffsetMs = DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS,
        onOffsetChange = actions.onAmllTtmlLyricDefaultOffsetMsChange
    )
    LyricsOffsetSliderListItem(
        targetId = "setting:bili_cc_subtitle_lyric_default_offset_ms",
        title = stringResource(CoreCommonR.string.settings_lyrics_offset_bili_cc_subtitle),
        description = stringResource(CoreCommonR.string.settings_lyrics_offset_bili_cc_subtitle_desc),
        offsetMs = offsets.biliCcSubtitleLyricDefaultOffsetMs,
        defaultOffsetMs = DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS,
        onOffsetChange = actions.onBiliCcSubtitleLyricDefaultOffsetMsChange
    )
    Spacer(Modifier.height(12.dp))
}
