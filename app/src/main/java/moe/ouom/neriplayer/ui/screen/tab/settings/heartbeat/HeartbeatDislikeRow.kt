package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsCardFallbackColor
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsListSpacing
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 列表在分组卡片里的位置，决定这一行画哪几个圆角。 */
internal enum class DislikeRowPosition { SINGLE, FIRST, MIDDLE, LAST }

private val DislikeRowPosition.continuesGroup: Boolean
    get() = this == DislikeRowPosition.MIDDLE || this == DislikeRowPosition.LAST

/**
 * 设置页列表的每个 item 之间固定隔着 [gap]。分组里第二行起向上占掉这段间距，整组才连成一张卡片；
 * 行仍是独立的 lazy item，不必把整个名单塞进一个 item。
 */
private fun Modifier.absorbListGap(gap: Dp, enabled: Boolean): Modifier =
    if (!enabled) this else layout { measurable, constraints ->
        val gapPx = gap.roundToPx()
        val placeable = measurable.measure(constraints)
        layout(placeable.width, (placeable.height - gapPx).coerceAtLeast(0)) {
            placeable.place(0, -gapPx)
        }
    }

internal fun dislikeRowPosition(index: Int, count: Int): DislikeRowPosition = when {
    count <= 1 -> DislikeRowPosition.SINGLE
    index == 0 -> DislikeRowPosition.FIRST
    index == count - 1 -> DislikeRowPosition.LAST
    else -> DislikeRowPosition.MIDDLE
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DislikeListRow(
    item: DislikeListItem,
    nowMs: Long,
    position: DislikeRowPosition,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val highlight by animateColorAsState(
        when {
            !selected -> Color.Transparent
            NeriDesign.isClean -> MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
            else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
        },
        label = "dislike_row_highlight",
    )
    Column(
        modifier
            .absorbListGap(settingsListSpacing, position.continuesGroup)
            .fillMaxWidth()
            .clip(position.shape(dislikeGroupCorner()))
            .background(settingsCardFallbackColor)
            .background(highlight)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
    ) {
        if (position.continuesGroup) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 80.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DislikeArtwork(item, selectionMode, selected)
            Spacer(Modifier.width(16.dp))
            DislikeRowText(item, Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            DislikeStatusBadge(item, nowMs)
        }
    }
}

@Composable
private fun DislikeRowText(item: DislikeListItem, modifier: Modifier) {
    val isArtist = item.entry.kind == DislikeKind.ARTIST
    Column(modifier) {
        Text(
            text = item.displayName(),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = if (item.status == DislikeStatus.EXPIRED) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = if (isArtist) {
                stringResource(R.string.heartbeat_dislike_artist_subtitle)
            } else {
                item.subtitle ?: stringResource(R.string.heartbeat_dislike_song_subtitle)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun DislikeListItem.displayName(): String = name ?: when (entry.kind) {
    DislikeKind.SONG -> stringResource(R.string.heartbeat_dislike_unknown_song, entry.key.substringAfterLast(':'))
    DislikeKind.ARTIST -> stringResource(R.string.heartbeat_dislike_unknown_artist, entry.key.substringAfterLast(':'))
}

/**
 * 封面区。歌曲用专辑封面，歌手画成圆形头像：没有头像图时按名字取色画首字，
 * 一眼就能和歌曲行区分开。多选时右下角浮出勾选圆点。
 */
@Composable
internal fun DislikeArtwork(
    item: DislikeListItem,
    selectionMode: Boolean,
    selected: Boolean,
    size: Dp = 48.dp,
) {
    val isArtist = item.entry.kind == DislikeKind.ARTIST
    val shape = if (isArtist) CircleShape else NeriDesign.tokens.coverSmallShape
    Box(Modifier.size(size + 4.dp)) {
        Box(
            Modifier
                .size(size)
                .clip(shape)
                // 失效条目的封面压暗，和仍在生效的条目拉开层次
                .graphicsLayer { alpha = if (item.status == DislikeStatus.EXPIRED) 0.45f else 1f },
        ) {
            when {
                !item.coverUrl.isNullOrBlank() -> AsyncImage(
                    model = item.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                isArtist -> ArtistMonogram(item.displayName())
                else -> SongPlaceholder()
            }
        }
        AnimatedVisibility(
            visible = selectionMode,
            enter = scaleIn(),
            exit = scaleOut(),
            modifier = Modifier.align(Alignment.BottomEnd),
        ) {
            SelectionDot(selected)
        }
    }
}

@Composable
private fun SelectionDot(selected: Boolean) {
    val fill by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        label = "dislike_selection_dot",
    )
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(fill)
            .border(2.dp, if (selected) fill else MaterialTheme.colorScheme.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun ArtistMonogram(name: String) {
    val clean = NeriDesign.isClean
    val gradient = remember(name) { monogramColors(name) }
    // Material You 下用当前配色的二级容器色，跟着壁纸取色走；Clean 才用固定的渐变
    val background = if (clean) {
        Modifier.background(Brush.linearGradient(gradient))
    } else {
        Modifier.background(MaterialTheme.colorScheme.secondaryContainer)
    }
    Box(
        Modifier
            .fillMaxSize()
            .then(background),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name.trim().firstOrNull()?.uppercase().orEmpty(),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (clean) Color.White else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun SongPlaceholder() {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                if (NeriDesign.isClean) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 名字决定头像配色：同一位歌手在任何设备上都是同一对颜色。 */
internal fun monogramColors(name: String): List<Color> {
    val palette = MonogramPalette
    val index = (name.trim().lowercase().hashCode() and Int.MAX_VALUE) % palette.size
    return palette[index]
}

private val MonogramPalette = listOf(
    listOf(Color(0xFFFF8A80), Color(0xFFE0457B)),
    listOf(Color(0xFFFFB74D), Color(0xFFF4511E)),
    listOf(Color(0xFF81C784), Color(0xFF00897B)),
    listOf(Color(0xFF64B5F6), Color(0xFF3949AB)),
    listOf(Color(0xFFBA68C8), Color(0xFF5E35B1)),
    listOf(Color(0xFF4DD0E1), Color(0xFF00838F)),
)

/** 行尾的状态徽标：颜色说明属于哪一组，文字说明还剩多少。 */
@Composable
private fun DislikeStatusBadge(item: DislikeListItem, nowMs: Long) {
    val colors = item.status.colors()
    val tint = colors.onContainer
    Row(
        modifier = Modifier
            .clip(dislikePillShape)
            .background(colors.container)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = item.status.icon(),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = badgeText(item, nowMs),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
        )
    }
}

@Composable
private fun badgeText(item: DislikeListItem, nowMs: Long): String {
    val entry = item.entry
    val days = entry.blockUntilMs?.takeIf { it > nowMs }?.let { remainingDays(it, nowMs) }
    return when (item.status) {
        DislikeStatus.PERMANENT -> stringResource(R.string.heartbeat_dislike_badge_permanent)
        DislikeStatus.EXPIRED -> stringResource(R.string.heartbeat_dislike_badge_expired)
        DislikeStatus.DATE -> stringResource(R.string.heartbeat_dislike_badge_days, days ?: 1)
        DislikeStatus.COUNT -> {
            val count = stringResource(
                R.string.heartbeat_dislike_badge_count,
                entry.skippedCount,
                entry.suppressCount ?: 0,
            )
            if (days == null) count else count + stringResource(R.string.heartbeat_dislike_separator) +
                stringResource(R.string.heartbeat_dislike_badge_days_short, days)
        }
    }
}

private fun DislikeRowPosition.shape(corner: Dp): Shape = when (this) {
    DislikeRowPosition.SINGLE -> RoundedCornerShape(corner)
    DislikeRowPosition.FIRST -> RoundedCornerShape(topStart = corner, topEnd = corner)
    DislikeRowPosition.MIDDLE -> RoundedCornerShape(0.dp)
    DislikeRowPosition.LAST -> RoundedCornerShape(bottomStart = corner, bottomEnd = corner)
}

/** 与设置页分组卡片同样的圆角，整段列表看起来就是一张卡。 */
@Composable
internal fun dislikeGroupCorner(): Dp = if (NeriDesign.isClean) 22.dp else 24.dp
