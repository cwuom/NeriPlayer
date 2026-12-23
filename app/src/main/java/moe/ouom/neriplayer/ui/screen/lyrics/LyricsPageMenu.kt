package moe.ouom.neriplayer.ui.screen.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.ui.screen.nowplaying.MoreOptionsLyricContent
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LoadedLyricsState
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.effectivePhoneticLyrics
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary

/**
 * 歌词页和播放页打开的是同一个“更多”面板，这里是歌词页自己拿不到、由播放页交给它的部分
 *
 * [lyricContent] 必须是加载到的原歌词：编辑信息会保存它，歌词页显示的那份可能带有自动算出来的逐字时间
 */
class LyricsPageMenu(
    val lyricContent: () -> MoreOptionsLyricContent = { MoreOptionsLyricContent(emptyList(), emptyList()) },
    val audioInfo: PlaybackAudioInfo? = null,
    val onShowQualitySwitch: () -> Unit = {},
    val onEnterArtist: (NeteaseArtistSummary) -> Unit = {},
    val onEnterPlaylist: (PlaylistSummary) -> Unit = {},
    val onOpenComments: () -> Unit = {}
)

@Composable
internal fun rememberLyricsPageMenu(
    source: LoadedLyricsState,
    hasTranslation: Boolean,
    hasPhonetic: Boolean,
    audioInfo: PlaybackAudioInfo?,
    qualitySwitchShown: MutableState<Boolean>,
    commentSheetShown: MutableState<Boolean>,
    onEnterArtist: (NeteaseArtistSummary) -> Unit,
    onEnterPlaylist: (PlaylistSummary) -> Unit
): LyricsPageMenu = remember(source, hasTranslation, hasPhonetic, audioInfo, onEnterArtist, onEnterPlaylist) {
    LyricsPageMenu(
        lyricContent = {
            MoreOptionsLyricContent(
                lyrics = source.lyrics,
                translatedLyrics = source.translatedLyrics,
                romanizedLyrics = source.effectivePhoneticLyrics(),
                hasTranslation = hasTranslation,
                hasPhonetic = hasPhonetic
            )
        },
        audioInfo = audioInfo,
        onShowQualitySwitch = { qualitySwitchShown.value = true },
        onEnterArtist = onEnterArtist,
        onEnterPlaylist = onEnterPlaylist,
        onOpenComments = { commentSheetShown.value = true }
    )
}
