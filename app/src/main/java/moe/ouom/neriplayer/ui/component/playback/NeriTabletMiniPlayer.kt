package moe.ouom.neriplayer.ui.component.playback

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.ui.draw.drawBehind
import moe.ouom.neriplayer.ui.component.common.MorphIcon
import moe.ouom.neriplayer.ui.component.common.settleOnChange
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.ui.component.playback.progress.SeekTrackInk
import moe.ouom.neriplayer.ui.component.playback.progress.rememberChorusAccent
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.util.format.formatDuration

data class MiniPlayerTabletControls(
    val trackKey: String?,
    val positionMs: () -> Long,
    val durationMs: Long,
    val seekEnabled: Boolean,
    val shuffleEnabled: Boolean,
    val repeatMode: Int,
    val onSeek: (Long) -> Unit,
    val onShuffle: () -> Unit,
    val onRepeat: () -> Unit,
    val onVolume: () -> Unit,
    val onListenTogether: () -> Unit,
    val onQueue: () -> Unit,
    /** 在进度线上给高潮段着色；没有结论时为 null */
    val insight: TrackInsight? = null
)

internal enum class TabletMiniPlayerLayout {
    Full, Compact, Overflow, Minimal
}

internal fun tabletMiniPlayerLayout(width: Dp): TabletMiniPlayerLayout = when {
    !width.value.isFinite() -> TabletMiniPlayerLayout.Minimal
    width >= 840.dp -> TabletMiniPlayerLayout.Full
    width >= 600.dp -> TabletMiniPlayerLayout.Compact
    width >= 480.dp -> TabletMiniPlayerLayout.Overflow
    else -> TabletMiniPlayerLayout.Minimal
}

internal fun miniPlayerProgress(positionMs: Long, durationMs: Long): Float =
    if (durationMs > 0L) (positionMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f) else 0f

internal fun miniPlayerSeekPosition(progress: Float, durationMs: Long): Long =
    if (durationMs > 0L && progress.isFinite()) {
        (progress.coerceIn(0f, 1f).toDouble() * durationMs).toLong().coerceIn(0L, durationMs)
    } else 0L

@Composable
internal fun TabletMiniPlayerContent(
    controls: MiniPlayerTabletControls,
    playPauseEnabled: Boolean,
    skipEnabled: Boolean = true,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
    cover: @Composable () -> Unit,
    metadata: @Composable (Modifier) -> Unit,
    playPauseIcon: @Composable () -> Unit
) {
    Box(Modifier.fillMaxWidth().height(NeriMiniPlayerDefaults.TabletHeight)) {
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .padding(start = 12.dp, end = 12.dp, top = NeriMiniPlayerDefaults.TabletProgressThickness)
        ) {
            val layout = tabletMiniPlayerLayout(maxWidth)
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    cover()
                    metadata(Modifier.weight(1f).testTag("miniPlayerMetadata").settleOnChange(controls.trackKey))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (layout == TabletMiniPlayerLayout.Full) {
                        TabletMiniPlayerAction(
                            icon = Icons.Outlined.Shuffle,
                            label = CoreCommonR.string.player_shuffle,
                            tag = "miniPlayerShuffle",
                            onClick = controls.onShuffle,
                            active = controls.shuffleEnabled
                        )
                    }
                    if (layout != TabletMiniPlayerLayout.Minimal) {
                        TabletMiniPlayerAction(
                            icon = Icons.Outlined.SkipPrevious,
                            label = CoreCommonR.string.player_previous,
                            tag = "miniPlayerPrevious",
                            onClick = onPrevious,
                            enabled = skipEnabled
                        )
                    }
                    HapticIconButton(
                        onClick = onPlayPause,
                        enabled = playPauseEnabled,
                        modifier = Modifier.size(48.dp).testTag("miniPlayerPlayPause")
                    ) {
                        val key by animateColorAsState(
                            if (playPauseEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = .12f),
                            NeriMotion.smooth(), label = "mini-play"
                        )
                        Box(
                            Modifier.size(40.dp).drawBehind { drawCircle(key) },
                            contentAlignment = Alignment.Center
                        ) { playPauseIcon() }
                    }
                    if (layout != TabletMiniPlayerLayout.Minimal) {
                        TabletMiniPlayerAction(
                            icon = Icons.Outlined.SkipNext,
                            label = CoreCommonR.string.player_next,
                            tag = "miniPlayerNext",
                            onClick = onNext,
                            enabled = skipEnabled
                        )
                    }
                    if (layout == TabletMiniPlayerLayout.Full) {
                        TabletMiniPlayerAction(
                            icon = if (controls.repeatMode == Player.REPEAT_MODE_ONE) {
                                Icons.Filled.RepeatOne
                            } else Icons.Outlined.Repeat,
                            label = CoreCommonR.string.player_repeat,
                            tag = "miniPlayerRepeat",
                            onClick = controls.onRepeat,
                            active = controls.repeatMode != Player.REPEAT_MODE_OFF
                        )
                    }
                }
                Row(
                    modifier = if (layout == TabletMiniPlayerLayout.Full) Modifier.weight(1f) else Modifier,
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val showUtilities = layout == TabletMiniPlayerLayout.Full || layout == TabletMiniPlayerLayout.Compact
                    if (showUtilities) {
                        TabletMiniPlayerAction(
                            icon = Icons.AutoMirrored.Outlined.VolumeUp,
                            label = CoreCommonR.string.mini_player_volume,
                            tag = "miniPlayerVolume",
                            onClick = controls.onVolume
                        )
                        TabletMiniPlayerAction(
                            icon = Icons.Outlined.Groups,
                            label = CoreCommonR.string.listen_together_title,
                            tag = "miniPlayerListenTogether",
                            onClick = controls.onListenTogether
                        )
                        TabletMiniPlayerAction(
                            icon = Icons.AutoMirrored.Outlined.QueueMusic,
                            label = CoreCommonR.string.playlist_queue,
                            tag = "miniPlayerQueue",
                            onClick = controls.onQueue
                        )
                    }
                    if (layout == TabletMiniPlayerLayout.Full) {
                        TabletMiniPlayerAction(
                            icon = Icons.Outlined.ExpandLess,
                            label = CoreCommonR.string.player_now_playing,
                            tag = "miniPlayerExpand",
                            onClick = onExpand
                        )
                    } else {
                        TabletMiniPlayerOverflow(
                            controls = controls,
                            showUtilities = showUtilities,
                            showSkipItems = layout == TabletMiniPlayerLayout.Minimal,
                            skipEnabled = skipEnabled,
                            onPrevious = onPrevious,
                            onNext = onNext,
                            onExpand = onExpand
                        )
                    }
                }
            }
        }
        // 进度命中区域叠在顶部，避免它的高度把信息和控件向下挤
        TabletMiniPlayerProgress(controls)
    }
}

@Composable
private fun TabletMiniPlayerAction(
    icon: ImageVector,
    label: Int,
    tag: String,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true
) {
    val tint = if (!enabled) MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)
        else if (active) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSecondaryContainer
    HapticIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).testTag(tag)) {
        MorphIcon(icon, 24.dp, stringResource(label), animateColorAsState(tint, NeriMotion.smooth(), label = "mini-action").value)
    }
}

@Composable
private fun TabletMiniPlayerOverflow(
    controls: MiniPlayerTabletControls,
    showUtilities: Boolean,
    showSkipItems: Boolean,
    skipEnabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TabletMiniPlayerAction(
            icon = Icons.Outlined.MoreHoriz,
            label = CoreCommonR.string.nowplaying_more_options,
            tag = "miniPlayerOverflow",
            onClick = { expanded = true }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            @Composable
            fun ActionItem(icon: ImageVector, label: Int, callback: () -> Unit, enabled: Boolean = true) {
                DropdownMenuItem(
                    enabled = enabled,
                    text = { Text(stringResource(label)) },
                    leadingIcon = { Icon(icon, null) },
                    onClick = {
                        expanded = false
                        callback()
                    }
                )
            }
            if (showSkipItems) {
                ActionItem(Icons.Outlined.SkipPrevious, CoreCommonR.string.player_previous, onPrevious, skipEnabled)
                ActionItem(Icons.Outlined.SkipNext, CoreCommonR.string.player_next, onNext, skipEnabled)
            }
            ActionItem(Icons.Outlined.Shuffle, CoreCommonR.string.player_shuffle, controls.onShuffle)
            ActionItem(
                if (controls.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Outlined.Repeat,
                CoreCommonR.string.player_repeat,
                controls.onRepeat
            )
            if (!showUtilities) {
                ActionItem(Icons.AutoMirrored.Outlined.VolumeUp, CoreCommonR.string.mini_player_volume, controls.onVolume)
                ActionItem(Icons.Outlined.Groups, CoreCommonR.string.listen_together_title, controls.onListenTogether)
                ActionItem(Icons.AutoMirrored.Outlined.QueueMusic, CoreCommonR.string.playlist_queue, controls.onQueue)
            }
            ActionItem(Icons.Outlined.ExpandLess, CoreCommonR.string.player_now_playing, onExpand)
        }
    }
}

@Composable
internal fun TabletMiniPlayerTime(controls: MiniPlayerTabletControls, color: Color) {
    // 时间只显示到秒，进度线仍跟随每次位置更新
    val seconds by remember(controls.positionMs) {
        derivedStateOf { controls.positionMs().coerceAtLeast(0L) / 1_000L }
    }
    AutoSizingMiniPlayerText(
        text = "${formatDuration(seconds * 1_000L)} / " + formatDuration(controls.durationMs.coerceAtLeast(0L)),
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLineHeightDp = 12f,
        minVisualFontSizeSp = 9f,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun TabletMiniPlayerProgress(controls: MiniPlayerTabletControls) {
    val enabled = controls.seekEnabled && controls.durationMs > 0L
    var preview by remember(controls.trackKey, controls.durationMs, enabled) { mutableStateOf<Float?>(null) }
    val latestSeek by rememberUpdatedState(controls.onSeek)
    fun progress() = preview ?: miniPlayerProgress(controls.positionMs(), controls.durationMs)
    val color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)
    val track = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.18f)
    val description = stringResource(CoreCommonR.string.mini_player_progress)
    // 拖动时向下加粗代替圆点，加粗和收回都慢慢来
    val thickness by animateDpAsState(
        if (preview != null) NeriMiniPlayerDefaults.TabletProgressDragThickness else NeriMiniPlayerDefaults.TabletProgressThickness,
        NeriMotion.snappy(), label = "mini-progress"
    )
    val chorus = rememberChorusAccent(
        controls.trackKey, controls.durationMs, color, MaterialTheme.colorScheme.onSecondaryContainer, enabled,
        controls.insight
    )
    Canvas(
        Modifier.fillMaxWidth().height(NeriMiniPlayerDefaults.TabletProgressHeight)
            .clipToBounds().testTag("miniPlayerProgress")
            .semantics(mergeDescendants = true) {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(progress(), 0f..1f)
                if (enabled) setProgress { value ->
                    if (!value.isFinite()) false else {
                        latestSeek(miniPlayerSeekPosition(value, controls.durationMs))
                        true
                    }
                } else disabled()
            }
            .pointerInput(controls.trackKey, controls.durationMs, enabled) {
                detectTapGestures { offset ->
                    if (enabled) {
                        latestSeek(miniPlayerSeekPosition(offset.x / size.width.coerceAtLeast(1), controls.durationMs))
                    }
                }
            }
            .pointerInput(controls.trackKey, controls.durationMs, enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { preview = (it.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        preview = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onDragCancel = { preview = null },
                    onDragEnd = {
                        preview?.let { latestSeek(miniPlayerSeekPosition(it, controls.durationMs)) }
                        preview = null
                    }
                )
            }
    ) {
        // 进度线贴住迷你播放器顶边, 下方剩余高度只作触控区; 圆点会被顶边裁半, 所以只加粗线
        val strokeWidth = thickness.toPx().coerceAtMost(size.height)
        val y = strokeWidth / 2f
        val x = progress() * size.width
        // 这条线贴着边缘没有隆起的余地, 高潮段只着色
        val ink = chorus?.ink(size, this, SeekTrackInk(color, track, color))
        drawLine(ink?.inactiveBrush ?: SolidColor(track), Offset(0f, y), Offset(size.width, y), strokeWidth, StrokeCap.Butt)
        drawLine(ink?.activeBrush ?: SolidColor(color), Offset(0f, y), Offset(x, y), strokeWidth, StrokeCap.Butt)
    }
}
