package moe.ouom.neriplayer.ui.screen.lyrics

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlSize
import moe.ouom.neriplayer.ui.component.playback.NeriPlayPauseButton
import moe.ouom.neriplayer.ui.component.playback.PlaybackControlIndicator
import moe.ouom.neriplayer.ui.component.playback.lan.LanPlayerControls
import moe.ouom.neriplayer.ui.component.playback.scaleButtonSize
import moe.ouom.neriplayer.ui.component.playback.scaleIconSize
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingLyricsBoundsTransform
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingLyricsSharedTransitionElement
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingPrimaryGlyphRatio
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingWaitingIndicatorSize
import moe.ouom.neriplayer.ui.screen.nowplaying.resolvePlaybackActionToolbarLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.PlaybackToolbarActions
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.PlaybackToolbarButtons
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 播放键这一刻的状态 */
internal data class LyricsTransportState(
    val playing: Boolean,
    val waiting: Boolean,
    val routeMuted: Boolean,
    val usbPreparing: Boolean
)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun LyricsTransportControls(
    playbackSource: NowPlayingPlaybackSource,
    state: LyricsTransportState,
    lanControls: LanPlayerControls,
    controlSize: PlaybackControlSize,
    tabletLandscape: Boolean,
    sharedTransitionScope: SharedTransitionScope?,
    animatedContentScope: AnimatedContentScope?
) {
    val primaryControlSize = controlSize.scaleButtonSize(if (tabletLandscape) 56.dp else 52.dp)
    val secondaryControlSize = controlSize.scaleButtonSize(if (tabletLandscape) 46.dp else 42.dp)
    val secondaryControlIconSize = controlSize.scaleIconSize(32.dp)
    val primaryControlIconSize = (primaryControlSize * nowPlayingPrimaryGlyphRatio(NeriDesign.isClean)).coerceAtLeast(20.dp)
    Row(
        modifier = Modifier.fillMaxWidth().testTag("lyricsScreenPlaybackControls"),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        HapticIconButton(onClick = { playbackSource.previous() },
            enabled = lanControls.permissions.seek,
            modifier = Modifier
            .then(
                if (sharedTransitionScope != null && animatedContentScope != null) {
                    with(sharedTransitionScope) {
                        Modifier.sharedElement(
                            rememberSharedContentState(
                                key = NowPlayingLyricsSharedTransitionElement.PREVIOUS.key
                            ),
                            boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                            animatedVisibilityScope = animatedContentScope
                        )
                    }
                } else Modifier
            )
            .size(secondaryControlSize)
        ) {
            Icon(
                if (NeriDesign.isClean) Icons.Rounded.SkipPrevious else Icons.Outlined.SkipPrevious,
                contentDescription = stringResource(CoreCommonR.string.lyrics_previous),
                modifier = Modifier.size(secondaryControlIconSize)
            )
        }

        NeriPlayPauseButton(
            isPlaying = state.playing,
            onClick = { playbackSource.togglePlayPause() },
            enabled = !state.usbPreparing && lanControls.permissions.playPause,
            modifier = Modifier
                .then(
                    if (sharedTransitionScope != null && animatedContentScope != null) {
                        with(sharedTransitionScope) {
                            Modifier.sharedElement(
                                rememberSharedContentState(
                                    key = NowPlayingLyricsSharedTransitionElement.PLAY.key
                                ),
                                boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                animatedVisibilityScope = animatedContentScope
                            )
                        }
                    } else Modifier
                )
                .size(primaryControlSize)
        ) {
            PlaybackControlIndicator(
                isPlaying = state.playing,
                isPlaybackWaiting = state.waiting,
                immediateWaiting = lanControls.preparing,
                isAudioRouteMuted = state.routeMuted,
                playContentDescription = stringResource(CoreCommonR.string.lyrics_play),
                pauseContentDescription = stringResource(CoreCommonR.string.lyrics_pause),
                restoreVolumeContentDescription = stringResource(CoreCommonR.string.player_restore_volume),
                waitingContentDescription = stringResource(CoreCommonR.string.player_waiting),
                modifier = Modifier.size(primaryControlIconSize),
                progressIndicatorSize = nowPlayingWaitingIndicatorSize(primaryControlSize),
                iconSize = primaryControlIconSize
            )
        }

        HapticIconButton(onClick = { playbackSource.next() },
            enabled = lanControls.permissions.seek,
            modifier = Modifier
                .then(
                    if (sharedTransitionScope != null && animatedContentScope != null) {
                        with(sharedTransitionScope) {
                            Modifier.sharedElement(
                                rememberSharedContentState(
                                    key = NowPlayingLyricsSharedTransitionElement.NEXT.key
                                ),
                                boundsTransform = LocalNowPlayingLyricsBoundsTransform.current,
                                animatedVisibilityScope = animatedContentScope
                            )
                        }
                    } else Modifier
                )
                .size(secondaryControlSize)
        ) {
            Icon(
                if (NeriDesign.isClean) Icons.Rounded.SkipNext else Icons.Outlined.SkipNext,
                contentDescription = stringResource(CoreCommonR.string.lyrics_next),
                modifier = Modifier.size(secondaryControlIconSize)
            )
        }
    }
}

/** 底部操作栏，与播放页的工具栏保持一致 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun LyricsActionToolbar(
    actions: PlaybackToolbarActions,
    layout: LyricsPageLayout,
    controlSize: PlaybackControlSize,
    modifier: Modifier,
    sharedTransitionScope: SharedTransitionScope?,
    animatedContentScope: AnimatedContentScope?
) {
    BoxWithConstraints(
        modifier = modifier
            .widthIn(max = 720.dp)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .testTag("lyricsScreenActionToolbar")
    ) {
        actions.FitToWidth(maxWidth)
        val toolbarLayout = resolvePlaybackActionToolbarLayout(
            availableWidth = maxWidth,
            preferredHorizontalPadding = if (layout.tabletLandscape) 18.dp else 16.dp,
            defaultIconSize = controlSize.scaleIconSize(if (layout.tabletLandscape) 22.dp else 20.dp),
            preferredMinimumTouchTarget = controlSize.scaleButtonSize(48.dp),
            itemCount = actions.items.size.coerceAtLeast(1)
        )
        CompositionLocalProvider(
            LocalMinimumInteractiveComponentSize provides
                toolbarLayout.minimumInteractiveComponentSize
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(if (layout.tabletLandscape) 30.dp else 0.dp))
                    .background(
                        if (layout.tabletLandscape) {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.34f)
                        } else {
                            Color.Transparent
                        }
                    )
                    .padding(
                        horizontal = toolbarLayout.horizontalPadding,
                        vertical = if (layout.tabletLandscape) 8.dp else 4.dp
                    ),
                horizontalArrangement = when {
                    actions.items.size == 1 -> Arrangement.Center
                    toolbarLayout.useEqualWidthSlots -> Arrangement.Start
                    else -> Arrangement.SpaceBetween
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                PlaybackToolbarButtons(
                    actions, toolbarLayout.iconSize,
                    MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onSurface,
                    toolbarLayout.useEqualWidthSlots, sharedTransitionScope, animatedContentScope
                )
            }
        }
    }
}
