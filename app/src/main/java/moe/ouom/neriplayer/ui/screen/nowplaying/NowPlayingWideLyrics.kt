package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.settings.lyrics.scaledLyricFontSize
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.ui.component.common.appearLate
import moe.ouom.neriplayer.ui.component.common.settleOnChange
import moe.ouom.neriplayer.ui.component.lyrics.AdvancedLyricsView
import moe.ouom.neriplayer.ui.component.lyrics.LyricVisualSpec
import moe.ouom.neriplayer.ui.playback.gesture.modGestures
import moe.ouom.neriplayer.ui.playback.gesture.modLyricHold
import moe.ouom.neriplayer.ui.playback.gesture.modLyricTap
import moe.ouom.neriplayer.ui.screen.lyrics.LyricsContentPane
import moe.ouom.neriplayer.ui.screen.lyrics.LyricsContentViewport
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingLyricsPane
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingSyncedLyricActions
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingSyncedLyricContent
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingSyncedLyricPlayback
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.NowPlayingSyncedLyricStyle
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.resolveNowPlayingLyricsPosition
import moe.ouom.neriplayer.ui.screen.nowplaying.cover.shouldAdvanceNowPlayingLyrics

internal data class NowPlayingWideLyricsContent(
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry>,
    val phoneticLyrics: List<LyricEntry>,
    val plainTranslatedLyrics: List<LyricEntry>,
    val rawLyrics: String?,
    val rawTranslatedLyrics: String?,
    val synced: NowPlayingSyncedLyricContent
)

internal data class NowPlayingWideLyricsPreferences(
    val advancedEnabled: Boolean,
    val showSecondary: Boolean,
    val usePhonetic: Boolean,
    val fontScales: LyricFontScales,
    val blurEnabled: Boolean,
    val blurAmount: Float
)

internal data class NowPlayingWideLyricsTypography(
    val lyricScale: Float,
    val translationScale: Float,
    val baseFontSizeSp: Float,
    val syncedFontSizeSp: Float,
    val syncedTranslationFontSizeSp: Float
)

internal fun resolveNowPlayingWideLyricsTypography(
    fullPage: Boolean,
    compactHeight: Boolean,
    scales: LyricFontScales
): NowPlayingWideLyricsTypography {
    val page = resolveNowPlayingLyricFontPage(fullPage)
    val lyricScale = scales.scaleFor(scales.lyricTargetFor(page))
    val translationScale = scales.scaleFor(scales.translationTargetFor(page))
    return NowPlayingWideLyricsTypography(
        lyricScale = lyricScale,
        translationScale = translationScale,
        baseFontSizeSp = if (compactHeight) 18f else 24f,
        syncedFontSizeSp = scaledLyricFontSize(if (compactHeight) 18f else 22f, lyricScale),
        syncedTranslationFontSizeSp = scaledLyricFontSize(14f, translationScale)
    )
}

internal data class NowPlayingWideLyricsPresentation(
    val fullPage: Boolean,
    val coverMode: NowPlayingWideLyricsMode,
    val typography: NowPlayingWideLyricsTypography,
    val bottomContentInset: Dp,
    val useTabletLayout: Boolean
)

internal fun resolveNowPlayingWideLyricsPresentation(
    fullPage: Boolean,
    compactHeight: Boolean,
    phoneLandscape: Boolean,
    availableWidth: Dp,
    hasLyrics: Boolean,
    preferences: NowPlayingWideLyricsPreferences
): NowPlayingWideLyricsPresentation {
    val tabletLyrics = !phoneLandscape
    val effectiveFullPage = fullPage || tabletLyrics
    return NowPlayingWideLyricsPresentation(
        fullPage = effectiveFullPage,
        coverMode = resolveNowPlayingWideLyricsMode(hasLyrics, preferences.advancedEnabled),
        typography = resolveNowPlayingWideLyricsTypography(
            effectiveFullPage, compactHeight, preferences.fontScales
        ),
        bottomContentInset = if (compactHeight) 8.dp else 24.dp,
        useTabletLayout = tabletLyrics && availableWidth >= 720.dp
    )
}

internal data class NowPlayingWideLyricsSecondaryContent(
    val rawTranslation: String?,
    val lines: List<LyricEntry>?
)

internal fun resolveNowPlayingWideLyricsSecondaryContent(
    content: NowPlayingWideLyricsContent,
    showSecondary: Boolean,
    usePhonetic: Boolean
): NowPlayingWideLyricsSecondaryContent = NowPlayingWideLyricsSecondaryContent(
    rawTranslation = content.rawTranslatedLyrics.takeUnless { usePhonetic },
    lines = if (showSecondary) {
        if (usePhonetic) content.phoneticLyrics else content.translatedLyrics
    } else null
)

@Composable
internal fun NowPlayingWideLyrics(
    fullPage: Boolean,
    compactHeight: Boolean,
    phoneLandscape: Boolean,
    availableWidth: Dp,
    /** 换歌时要不要浮上来。小折叠手机半折时也走这里，它和手机一样直接换 */
    settles: Boolean,
    content: NowPlayingWideLyricsContent,
    preferences: NowPlayingWideLyricsPreferences,
    playback: NowPlayingSyncedLyricPlayback,
    lowPowerRendering: Boolean,
    actions: NowPlayingSyncedLyricActions,
    onSeekTo: (Long) -> Unit
) {
    val presentation = resolveNowPlayingWideLyricsPresentation(
        fullPage, compactHeight, phoneLandscape, availableWidth,
        content.lyrics.isNotEmpty(), preferences
    )
    // 平板上换歌、歌词刚找到时整块浮上来，不会一下子跳成另一首的词
    val shown = content.synced.playbackSessionKey to content.lyrics.isEmpty()
    BoxWithConstraints(Modifier.fillMaxSize().settleOnChange(shown, shift = 18.dp, enabled = settles)) {
        val viewport = resolveNowPlayingWideLyricViewport(maxHeight)
        if (presentation.fullPage) {
            NowPlayingFullWideLyrics(
                content, preferences, presentation, viewport, playback,
                lowPowerRendering, actions, onSeekTo
            )
        } else if (presentation.coverMode == NowPlayingWideLyricsMode.NO_LYRICS) {
            NowPlayingEmptyWideLyrics(maxHeight, Modifier.appearLate(content.synced.playbackSessionKey))
        } else {
            NowPlayingPopulatedCoverLyrics(
                content, preferences, presentation, viewport, playback, actions, onSeekTo
            )
        }
    }
}

@Composable
private fun NowPlayingFullWideLyrics(
    content: NowPlayingWideLyricsContent,
    preferences: NowPlayingWideLyricsPreferences,
    presentation: NowPlayingWideLyricsPresentation,
    viewport: NowPlayingWideLyricViewport,
    playback: NowPlayingSyncedLyricPlayback,
    lowPowerRendering: Boolean,
    actions: NowPlayingSyncedLyricActions,
    onSeekTo: (Long) -> Unit
) {
    LyricsContentPane(
        lyrics = content.lyrics,
        plainLyrics = content.synced.lines,
        plainTranslatedLyrics = content.plainTranslatedLyrics,
        translatedLyrics = content.translatedLyrics,
        phoneticLyrics = content.phoneticLyrics,
        playbackSessionKey = content.synced.playbackSessionKey,
        previewPositionOverrideMs = playback.previewPositionMs,
        advancedLyricsEnabled = presentation.coverMode == NowPlayingWideLyricsMode.ADVANCED,
        showLyricTranslation = preferences.showSecondary,
        lyricTranslationUsePhonetic = preferences.usePhonetic,
        lyricFontScale = presentation.typography.lyricScale,
        translationFontScale = presentation.typography.translationScale,
        lyricOffsetMs = content.synced.offsetMs,
        lyricBlurEnabled = preferences.blurEnabled,
        lyricBlurAmount = preferences.blurAmount,
        textColor = MaterialTheme.colorScheme.onBackground,
        rawLyrics = content.rawLyrics,
        rawTranslatedLyrics = content.rawTranslatedLyrics,
        playbackSpeed = playback.speed,
        isPlaying = playback.isPlaying,
        lowPowerRendering = lowPowerRendering,
        useTabletLayout = presentation.useTabletLayout,
        onLyricLongClick = actions.onLongClick,
        onSeekTo = onSeekTo,
        viewport = LyricsContentViewport(
            presentation.typography.baseFontSizeSp, viewport.offset,
            viewport.topFadeLength, viewport.bottomFadeLength, presentation.bottomContentInset
        )
    )
}

@Composable
private fun NowPlayingPopulatedCoverLyrics(
    content: NowPlayingWideLyricsContent,
    preferences: NowPlayingWideLyricsPreferences,
    presentation: NowPlayingWideLyricsPresentation,
    viewport: NowPlayingWideLyricViewport,
    playback: NowPlayingSyncedLyricPlayback,
    actions: NowPlayingSyncedLyricActions,
    onSeekTo: (Long) -> Unit
) {
    if (presentation.coverMode == NowPlayingWideLyricsMode.ADVANCED) {
        NowPlayingAdvancedWideLyrics(content, preferences, presentation, viewport, playback, actions, onSeekTo)
    } else {
        NowPlayingLyricsPane(
            content = content.synced,
            playback = playback.copy(
                isPlaying = shouldAdvanceNowPlayingLyrics(playback.isPlaying, playback.previewPositionMs)
            ),
            style = NowPlayingSyncedLyricStyle(
                textColor = MaterialTheme.colorScheme.onBackground,
                fontSize = presentation.typography.syncedFontSizeSp.sp,
                translationFontSize = presentation.typography.syncedTranslationFontSizeSp.sp,
                visualSpec = LyricVisualSpec(),
                blurEnabled = preferences.blurEnabled,
                blurAmount = preferences.blurAmount
            ),
            actions = actions,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun NowPlayingAdvancedWideLyrics(
    content: NowPlayingWideLyricsContent,
    preferences: NowPlayingWideLyricsPreferences,
    presentation: NowPlayingWideLyricsPresentation,
    viewport: NowPlayingWideLyricViewport,
    playback: NowPlayingSyncedLyricPlayback,
    actions: NowPlayingSyncedLyricActions,
    onSeekTo: (Long) -> Unit
) {
    val currentPosition by playback.positionFlow.collectPlaybackPosition()
    val secondary = resolveNowPlayingWideLyricsSecondaryContent(
        content, preferences.showSecondary, preferences.usePhonetic
    )
    AdvancedLyricsView(
        lyrics = content.lyrics,
        currentTimeMs = resolveNowPlayingLyricsPosition(playback.previewPositionMs, currentPosition),
        modifier = Modifier.fillMaxSize().modGestures(GestureArea.Lyrics),
        textColor = MaterialTheme.colorScheme.onBackground,
        lyricFontScale = presentation.typography.lyricScale,
        translationFontScale = presentation.typography.translationScale,
        baseFontSizeSp = presentation.typography.baseFontSizeSp,
        lyricOffsetMs = content.synced.offsetMs,
        rawLyrics = content.rawLyrics,
        rawTranslatedLyrics = secondary.rawTranslation,
        translatedLyrics = secondary.lines,
        showLyricTranslation = preferences.showSecondary,
        showPhoneticAsTranslation = preferences.usePhonetic,
        lyricBlurEnabled = preferences.blurEnabled,
        lyricBlurAmount = preferences.blurAmount,
        isPlaying = shouldAdvanceNowPlayingLyrics(playback.isPlaying, playback.previewPositionMs),
        animateViewportScroll = playback.previewPositionMs != null,
        offset = viewport.offset,
        keepAliveZone = 128.dp,
        playedLyricViewportFraction = 0.36f,
        topFadeLength = viewport.topFadeLength,
        bottomFadeLength = viewport.bottomFadeLength,
        bottomContentInset = presentation.bottomContentInset,
        onLyricLongClick = modLyricHold(actions.onLongClick),
        onSeekTo = modLyricTap(onSeekTo)
    )
}

@Composable
private fun NowPlayingEmptyWideLyrics(availableHeight: Dp, modifier: Modifier) {
    val iconSize = 36.dp
    val spacing = 12.dp
    val style = MaterialTheme.typography.titleMedium
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    val content: @Composable () -> Unit = {
        Icon(
            imageVector = Icons.Outlined.LibraryMusic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.size(iconSize)
        )
        Text(
            text = stringResource(CoreCommonR.string.lyrics_no_lyrics),
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
    if (availableHeight < iconSize + spacing + lineHeight) {
        Row(
            modifier = modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) { content() }
    } else {
        Column(
            modifier = modifier.fillMaxSize().padding(horizontal = 28.dp),
            verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) { content() }
    }
}
