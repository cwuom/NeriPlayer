package moe.ouom.neriplayer.ui.screen.nowplaying.actions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.cleanCardColor
import moe.ouom.neriplayer.ui.component.overlay.insetHairline
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.overlay.sheetHairlineColor
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

/*
 * Layout of the player's "more" panel: the song it acts on stays pinned on top, the few actions
 * people open it for sit in one row of tiles, and everything else is a roomy grouped list that
 * scrolls inside a capped height so the cover above it stays in view.
 *
 * The two styles share this structure and nothing else. Material: tonal circles and separated list
 * segments. Clean: plain line icons on white cards with inset hairlines.
 */

private val PanelSideInset = 16.dp
private val RowIconSlot = 24.dp
private val CleanCardShape = RoundedCornerShape(20.dp)
private val CleanTileShape = RoundedCornerShape(18.dp)
private val MaterialGroupShape = RoundedCornerShape(24.dp)
private val MaterialSegmentShape = RoundedCornerShape(4.dp)
private const val LargeTextScale = 1.25f

@Composable
internal fun MoreOptionsPanel(
    song: SongItem,
    offlineMode: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    val maxHeight = rememberSheetContentMaxHeight()
    val scrollState = rememberScrollState()
    val sheetColor = MaterialTheme.colorScheme.surface
    Column(Modifier.heightIn(max = maxHeight)) {
        MoreOptionsHeader(song, offlineMode)
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .sheetEdgeFade(
                    color = sheetColor,
                    hiddenAbove = { scrollState.value },
                    hiddenBelow = { scrollState.maxValue - scrollState.value }
                )
                .bottomSheetScrollGuard { scrollState.value == 0 }
                .verticalScroll(scrollState)
                .padding(bottom = 20.dp),
            content = content
        )
    }
}

@Composable
private fun MoreOptionsHeader(song: SongItem, offlineMode: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MoreOptionsCover(song, offlineMode)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = song.displayName(),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = song.displayArtist(),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MoreOptionsCover(song: SongItem, offlineMode: Boolean) {
    val shape = NeriDesign.tokens.coverSmallShape
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(shape)
            .background(colors.onSurface.copy(alpha = 0.06f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = colors.onSurfaceVariant)
        val coverUrl = rememberSongDisplayCoverUrl(song)
        if (!coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = offlineCachedImageRequest(
                    context = LocalContext.current,
                    data = coverUrl,
                    sizePx = 160,
                    offlineMode = offlineMode
                ),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(48.dp)
            )
        }
    }
}

/** Set inside the quick row: items there draw themselves as equal-width tiles. */
private val LocalQuickActionRow = staticCompositionLocalOf<RowScope?> { null }

@Composable
internal fun MoreOptionsQuickActions(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PanelSideInset)
            // 标签可能折成两行，按最高的一格统一高度
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(if (NeriDesign.isClean) 10.dp else 4.dp)
    ) {
        CompositionLocalProvider(LocalQuickActionRow provides this, content = content)
    }
}

/** Related entries in one card. A group whose entries all opt out takes no space at all. */
@Composable
internal fun MoreOptionsGroup(content: @Composable ColumnScope.() -> Unit) {
    val clean = NeriDesign.isClean
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .spacingUnlessEmpty(top = 12.dp)
            .padding(horizontal = PanelSideInset)
            .clip(if (clean) CleanCardShape else MaterialGroupShape)
            .background(if (clean) cleanCardColor else Color.Transparent),
        verticalArrangement = Arrangement.spacedBy(if (clean) 0.dp else 2.dp),
        content = content
    )
}

private fun Modifier.spacingUnlessEmpty(top: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val inset = if (placeable.height > 0) top.roundToPx() else 0
    layout(placeable.width, placeable.height + inset) { placeable.place(0, inset) }
}

/**
 * One entry of the panel, drawn as a tile or a list row depending on where it sits. [opensPage]
 * adds the trailing chevron in the clean list; plain toggles leave it out. [highlighted] marks a
 * tile whose feature is running.
 */
@Composable
internal fun MoreOptionsItem(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    busy: Boolean = false,
    subtitle: String? = null,
    marked: Boolean = false,
    opensPage: Boolean = true,
    highlighted: Boolean = false
) {
    val quickRow = LocalQuickActionRow.current
    when {
        quickRow != null -> MoreOptionsTile(
            title = title,
            icon = icon,
            onClick = onClick,
            enabled = enabled,
            busy = busy,
            highlighted = highlighted,
            modifier = with(quickRow) { Modifier.weight(1f).fillMaxHeight() }
        )
        NeriDesign.isClean -> CleanOptionsRow(title, icon, onClick, enabled, busy, subtitle, marked, opensPage)
        else -> MaterialOptionsRow(title, icon, onClick, enabled, busy, subtitle, marked)
    }
}

@Composable
private fun MoreOptionsTile(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean,
    busy: Boolean,
    highlighted: Boolean,
    modifier: Modifier
) {
    val clean = NeriDesign.isClean
    val colors = MaterialTheme.colorScheme
    val ink = if (highlighted) colors.primary else colors.onSurface
    Column(
        modifier = modifier
            .clip(if (clean) CleanTileShape else MaterialGroupShape)
            .background(if (clean) cleanCardColor else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = if (clean) 13.dp else 8.dp)
            .alpha(if (enabled) 1f else DisabledAlpha),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (clean) 7.dp else 8.dp)
    ) {
        if (clean) {
            MoreOptionsGlyph(icon, ink, busy)
        } else {
            MaterialGlyphCircle(icon, busy, marked = false, size = 52.dp)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CleanOptionsRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean,
    busy: Boolean,
    subtitle: String?,
    marked: Boolean,
    opensPage: Boolean
) {
    val colors = MaterialTheme.colorScheme
    // 字号放大后尾部文字会把标题挤没，改放到标题下方
    val valueBelow = LocalDensity.current.fontScale > LargeTextScale
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .insetHairline(sheetHairlineColor, start = 54.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
            .alpha(if (enabled) 1f else DisabledAlpha),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MoreOptionsGlyph(icon, if (marked) colors.error else colors.onSurface, busy)
        Spacer(Modifier.width(14.dp))
        val value = subtitle.takeUnless { valueBelow || it.isNullOrBlank() }
        // 有尾部文字时标题先占够自己的宽度，剩下的都留给尾部文字
        MoreOptionsTexts(title, subtitle.takeIf { valueBelow }, if (value == null) Modifier.weight(1f) else Modifier)
        if (value != null) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f).padding(start = 12.dp)
            )
        }
        if (opensPage) {
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.padding(start = 2.dp).size(20.dp)
            )
        } else {
            Spacer(Modifier.width(4.dp))
        }
    }
}

@Composable
private fun MaterialOptionsRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean,
    busy: Boolean,
    subtitle: String?,
    marked: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialSegmentShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(horizontal = 14.dp, vertical = 9.dp)
            .alpha(if (enabled) 1f else DisabledAlpha),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MaterialGlyphCircle(icon, busy, marked, size = 40.dp)
        Spacer(Modifier.width(14.dp))
        MoreOptionsTexts(title, subtitle, Modifier.weight(1f))
    }
}

@Composable
private fun MoreOptionsTexts(title: String, subtitle: String?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MaterialGlyphCircle(icon: ImageVector, busy: Boolean, marked: Boolean, size: Dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (marked) colors.errorContainer else colors.secondaryContainer),
        contentAlignment = Alignment.Center
    ) {
        MoreOptionsGlyph(icon, if (marked) colors.onErrorContainer else colors.onSecondaryContainer, busy)
    }
}

@Composable
private fun MoreOptionsGlyph(icon: ImageVector, tint: Color, busy: Boolean) {
    Box(Modifier.size(RowIconSlot), contentAlignment = Alignment.Center) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(20.dp), color = tint, strokeWidth = 2.dp)
        } else {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        }
    }
}

private const val DisabledAlpha = 0.4f
