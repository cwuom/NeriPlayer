package moe.ouom.neriplayer.ui.bigscreen.player

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.hasSungLines
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.LocalBigSpace
import moe.ouom.neriplayer.ui.component.common.appearLate
import moe.ouom.neriplayer.ui.component.lyrics.AdvancedLyricsView
import moe.ouom.neriplayer.ui.component.lyrics.LyricBrightness
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.collectPlaybackPosition
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.LoadedLyricsState
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.NowPlayingLyricsLoadRequest
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.NowPlayingLyricsRefreshVersions
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.RunningLyricAligner
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.rememberNowPlayingLyricOffset
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.rememberNowPlayingLyricsLoadOwner
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.rememberNowPlayingWordAlignment
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.rememberWordTimedLyrics
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.script.rememberReaderScriptLyrics

/** 隔着客厅看，没唱到的行也要认得出字，所以比手机上亮 */
private val BigLyricBrightness = LyricBrightness(inactiveLine = 0.42f, unsungWord = 0.42f, inactiveUnsungWord = 1f)

/** 播放页的歌词：方向键不会停在上面；触摸屏上可以自己滑，点一句跳到那里 */
@Composable
internal fun BigPlayerLyrics(lyrics: BigLyrics, sizeSp: Float, modifier: Modifier = Modifier, bottomFade: Dp = 110.dp, emptyHint: Boolean = true) {
    val repo = AppContainer.settingsRepo
    val source = LocalNowPlayingPlaybackSource.current
    val touch = LocalBigSpace.current.touch
    val position by source.playbackPositionFlow.collectPlaybackPosition()
    val playing by source.isPlayingFlow.collectAsStateWithLifecycle()
    val sound by source.playbackSoundStateFlow.collectAsStateWithLifecycle()
    val showTranslation by repo.showLyricTranslationFlow.collectAsStateWithLifecycle(initialValue = true)
    val usePhonetic by repo.lyricTranslationUsePhoneticFlow.collectAsStateWithLifecycle(initialValue = false)
    val scale by repo.lyricFontScaleFlow.collectAsStateWithLifecycle(initialValue = 1f)
    BoxWithConstraints(modifier.focusProperties { onEnter = { cancelFocusChange() } }.focusGroup(), contentAlignment = Alignment.Center) {
        // 又宽又矮的车机屏上，留白和淡出都要跟着变小，不然只看得到正在唱的这一句
        val height = maxHeight
        when {
            lyrics.state.lyrics.isNotEmpty() -> {
                val phonetic = usePhonetic && lyrics.state.phoneticLyrics.isNotEmpty()
                AdvancedLyricsView(
                    lyrics = lyrics.state.lyrics,
                    currentTimeMs = position,
                    modifier = Modifier.fillMaxSize(),
                    textColor = MaterialTheme.colorScheme.onSurface,
                    lyricFontScale = scale,
                    baseFontSizeSp = sizeSp,
                    lyricOffsetMs = lyrics.offsetMs,
                    rawLyrics = lyrics.state.rawLyrics,
                    // 音译可能是没有时间的纯文字，只有解析好的那份配上了时间
                    rawTranslatedLyrics = if (phonetic) null else lyrics.state.rawTranslatedLyrics,
                    translatedLyrics = if (phonetic) lyrics.state.phoneticLyrics else lyrics.state.translatedLyrics,
                    showLyricTranslation = showTranslation || phonetic,
                    showPhoneticAsTranslation = phonetic,
                    // 电视芯片普遍偏弱，不做逐行模糊
                    lyricBlurEnabled = false,
                    isPlaying = playing,
                    userScrollEnabled = touch,
                    // 叠加发光只在深色背景上看得见，浅色背景上字会变成白的
                    useAdditiveBlend = MaterialTheme.colorScheme.background.luminance() < 0.5f,
                    onSeekTo = { if (touch) PlayerManager.seekTo(it) },
                    playbackSpeed = sound.speed,
                    offset = minOf(150.dp, height * 0.278f),
                    playedLyricViewportFraction = 0.36f,
                    topFadeLength = minOf(70.dp, height * 0.14f),
                    bottomFadeLength = minOf(bottomFade, height * 0.24f),
                    brightness = BigLyricBrightness
                )
            }
            lyrics.state.plainLyrics.isNotEmpty() -> BigPlainLyrics(lyrics.state.plainLyrics)
            emptyHint -> Text(
                stringResource(CoreCommonR.string.lyrics_no_lyrics),
                modifier = Modifier.appearLate(source.currentSongFlow.collectAsStateWithLifecycle().value?.stableKey()),
                style = BigText.section,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 没有时间轴的歌词按播放进度慢慢往上走 */
@Composable
private fun BigPlainLyrics(lines: List<LyricEntry>) {
    val state = rememberLazyListState()
    val position by PlayerManager.playbackPositionFlow.collectAsStateWithLifecycle()
    val duration by PlayerManager.playbackDurationFlow.collectAsStateWithLifecycle()
    val target = bigPlainLyricIndex(position, duration, lines.size)
    LaunchedEffect(target) { state.animateScrollToItem(target) }
    LazyColumn(
        state = state,
        userScrollEnabled = false,
        contentPadding = PaddingValues(top = 40.dp, bottom = 300.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(lines.size) { index ->
            Text(lines[index].text, style = BigText.page.copy(fontWeight = FontWeight.Normal), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f))
        }
    }
}

internal fun bigPlainLyricIndex(position: Long, duration: Long, lines: Int): Int =
    if (duration <= 0L || lines == 0) 0 else (position.toFloat() / duration * lines).toInt().minus(1).coerceIn(0, lines - 1)

/** [read] 是简繁转换之前的歌词，“纯音乐，请欣赏”这类话要照原文认 */
internal class BigLyrics(val state: LoadedLyricsState, val offsetMs: Long, read: LoadedLyricsState = state) {
    /** 一句能跟着唱的都没有：没有歌词，或者只写着“纯音乐，请欣赏”和制作人员 */
    val isEmpty: Boolean by lazy(LazyThreadSafetyMode.NONE) { !read.lyrics.hasSungLines() && !read.plainLyrics.hasSungLines() }
}

/** 和手机播放页走同一套取词、逐词对齐和简繁转换 */
@Composable
internal fun rememberBigLyrics(song: SongItem?): BigLyrics {
    val context = LocalContext.current
    val repo = AppContainer.settingsRepo
    val source = LocalNowPlayingPlaybackSource.current
    val mediaUrl by source.currentMediaUrlFlow.collectAsStateWithLifecycle()
    val wordTimed by repo.preferWordTimedLyricsFlow.collectAsStateWithLifecycle(initialValue = source.preferWordTimedLyrics)
    val defaultSource by repo.defaultLyricSourceFlow.collectAsStateWithLifecycle(initialValue = source.defaultLyricSource)
    val revision by source.lyricsPreferenceRevisionFlow.collectAsStateWithLifecycle()
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val downloadedLyrics by ManagedDownloadStorage.lyricsRefreshVersion.collectAsStateWithLifecycle()
    val owner = rememberNowPlayingLyricsLoadOwner(
        request = NowPlayingLyricsLoadRequest(context, song, mediaUrl, wordTimed, defaultSource, cachedPreferredLyrics = null),
        versions = NowPlayingLyricsRefreshVersions(revision, downloads, downloadedLyrics),
        stages = source.lyricsStages
    )
    val loaded = owner.state
    val offset = rememberNowPlayingLyricOffset(
        repo, song, loaded.preferredSource, isBiliCcSubtitleLyrics = source.isBiliCcSubtitleLyricsActive(song)
    )
    val alignment = rememberNowPlayingWordAlignment(song, loaded.lyrics, offset, RunningLyricAligner)
    val shown = rememberReaderScriptLyrics(rememberWordTimedLyrics(loaded, alignment))
    return remember(shown, offset, loaded) { BigLyrics(shown, offset, loaded) }
}
