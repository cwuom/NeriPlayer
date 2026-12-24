package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.PlaybackToolbarActions
import moe.ouom.neriplayer.ui.screen.nowplaying.toolbar.PlaybackToolbarButtons
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingTabletopGrid
import moe.ouom.neriplayer.ui.screen.nowplaying.PlaybackActionToolbarLayout
import moe.ouom.neriplayer.ui.screen.nowplaying.resolvePlaybackActionToolbarLayout

internal data class NowPlayingCoverToolbarLayoutSpec(
    val wideLandscape: Boolean,
    val compactPortrait: Boolean,
    val docked: Boolean,
    val iconSize: Dp,
    val minimumTouchTarget: Dp,
    val compactHeight: Boolean = false,
    val tabletop: Boolean = false
)

internal fun resolveNowPlayingCoverToolbarLayoutSpec(
    wideLandscape: Boolean,
    compactPortrait: Boolean,
    dockEnabled: Boolean,
    iconSize: Dp,
    minimumTouchTarget: Dp,
    compactHeight: Boolean,
    tabletop: Boolean = false
): NowPlayingCoverToolbarLayoutSpec = NowPlayingCoverToolbarLayoutSpec(
    wideLandscape = wideLandscape,
    compactPortrait = compactPortrait,
    // 短横屏把高度留给封面和歌词，不使用增加留白的装饰底座
    docked = dockEnabled && !compactHeight,
    iconSize = iconSize,
    minimumTouchTarget = minimumTouchTarget,
    compactHeight = compactHeight,
    tabletop = tabletop
)

internal fun toolbarWidthFraction(spec: NowPlayingCoverToolbarLayoutSpec): Float =
    if (spec.wideLandscape && !spec.compactHeight) 0.9f else 1f

internal fun toolbarHorizontalInset(spec: NowPlayingCoverToolbarLayoutSpec): Dp =
    if (spec.wideLandscape || spec.tabletop) 0.dp else toolbarPortraitHorizontalInset(spec.compactPortrait)

private fun toolbarPortraitHorizontalInset(compactPortrait: Boolean): Dp =
    if (compactPortrait) 4.dp else 16.dp

internal fun toolbarVerticalInset(spec: NowPlayingCoverToolbarLayoutSpec): Dp =
    if (spec.wideLandscape || spec.compactHeight) 0.dp else 8.dp

private fun toolbarBottomInset(spec: NowPlayingCoverToolbarLayoutSpec): Dp =
    if (spec.wideLandscape) 0.dp else toolbarPortraitBottomInset(spec.docked)

private fun toolbarPortraitBottomInset(docked: Boolean): Dp = if (docked) 2.dp else 0.dp

internal fun toolbarPreferredPadding(spec: NowPlayingCoverToolbarLayoutSpec): Dp =
    if (spec.compactPortrait || spec.compactHeight) 0.dp else toolbarExpandedPreferredPadding(spec)

private fun toolbarExpandedPreferredPadding(spec: NowPlayingCoverToolbarLayoutSpec): Dp =
    if (spec.docked || spec.wideLandscape) 18.dp else 6.dp

internal fun toolbarRowVerticalPadding(spec: NowPlayingCoverToolbarLayoutSpec): Dp =
    if (spec.compactHeight) 0.dp else if (spec.docked || spec.wideLandscape) 12.dp else 8.dp

internal fun toolbarRowArrangement(
    layout: PlaybackActionToolbarLayout,
    spec: NowPlayingCoverToolbarLayoutSpec
): Arrangement.Horizontal = when {
    layout.useEqualWidthSlots -> Arrangement.Start
    // 半折叠时和上方播放键用同一种等宽格子
    spec.tabletop -> NowPlayingTabletopGrid
    else -> toolbarSpacedArrangement(spec)
}

private fun toolbarSpacedArrangement(spec: NowPlayingCoverToolbarLayoutSpec): Arrangement.Horizontal =
    if (spec.wideLandscape || spec.docked) Arrangement.SpaceEvenly else Arrangement.SpaceBetween

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun NowPlayingCoverActionToolbar(
    spec: NowPlayingCoverToolbarLayoutSpec,
    activeColor: Color,
    actions: PlaybackToolbarActions,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope
) {
    Column(
        modifier = Modifier
            .fillMaxWidth(toolbarWidthFraction(spec))
            .then(
                if (spec.wideLandscape) Modifier
                else Modifier.windowInsetsPadding(WindowInsets.navigationBars)
            )
            .padding(
                horizontal = toolbarHorizontalInset(spec),
                vertical = toolbarVerticalInset(spec)
            )
            .padding(bottom = toolbarBottomInset(spec)),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        NowPlayingCoverToolbarDock(spec, activeColor, actions, sharedTransitionScope, animatedVisibilityScope)
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun NowPlayingCoverToolbarDock(
    spec: NowPlayingCoverToolbarLayoutSpec,
    activeColor: Color,
    actions: PlaybackToolbarActions,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope
) {
    if (spec.docked) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(30.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.40f),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.12f)
            )
        ) {
            NowPlayingCoverToolbarContent(spec, activeColor, actions, sharedTransitionScope, animatedVisibilityScope)
        }
    } else {
        NowPlayingCoverToolbarContent(spec, activeColor, actions, sharedTransitionScope, animatedVisibilityScope)
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun NowPlayingCoverToolbarContent(
    spec: NowPlayingCoverToolbarLayoutSpec,
    activeColor: Color,
    actions: PlaybackToolbarActions,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        actions.FitToWidth(maxWidth)
        val layout =
            resolvePlaybackActionToolbarLayout(
                availableWidth = maxWidth,
                preferredHorizontalPadding = toolbarPreferredPadding(spec),
                defaultIconSize = spec.iconSize,
                preferredMinimumTouchTarget = spec.minimumTouchTarget,
                itemCount = actions.items.size.coerceAtLeast(1)
            )
        CompositionLocalProvider(
            LocalMinimumInteractiveComponentSize provides layout.minimumInteractiveComponentSize
        ) {
            NowPlayingCoverToolbarRow(spec, layout, activeColor, actions, sharedTransitionScope, animatedVisibilityScope)
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun NowPlayingCoverToolbarRow(
    spec: NowPlayingCoverToolbarLayoutSpec,
    layout: PlaybackActionToolbarLayout,
    activeColor: Color,
    actions: PlaybackToolbarActions,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(
            horizontal = layout.horizontalPadding,
            vertical = toolbarRowVerticalPadding(spec)
        ),
        horizontalArrangement = if (actions.items.size == 1) Arrangement.Center else toolbarRowArrangement(layout, spec),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PlaybackToolbarButtons(
            actions, layout.iconSize, activeColor, LocalContentColor.current,
            layout.useEqualWidthSlots, sharedTransitionScope, animatedVisibilityScope
        )
    }
}
