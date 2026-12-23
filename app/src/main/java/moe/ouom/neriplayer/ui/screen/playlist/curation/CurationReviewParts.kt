package moe.ouom.neriplayer.ui.screen.playlist.curation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.SwapHoriz
import moe.ouom.neriplayer.ui.component.control.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.control.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

private const val LYRIC_PREVIEW_LINES = 6

/** 核对列表里的一首歌：点一下展开细节，右边勾选整首 */
@Composable
internal fun CurationReviewRowFrame(
    highlighted: Boolean,
    expandable: Boolean,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    selection: ToggleableState,
    selectable: Boolean,
    onSelect: (Boolean) -> Unit,
    cover: @Composable () -> Unit,
    summary: @Composable ColumnScope.() -> Unit,
    details: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val containerColor by animateColorAsState(
        targetValue = if (highlighted) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(220),
        label = "local-curation-row-container"
    )
    Surface(
        shape = neriRoundedShape(18.dp),
        color = containerColor,
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = expandable) {
                        context.performHapticFeedback()
                        onToggleExpanded()
                    }
                    .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                cover()
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    content = summary
                )
                if (expandable) CurationRowChevron(expanded)
                TriStateCheckbox(
                    state = selection,
                    enabled = selectable,
                    onClick = { onSelect(selection != ToggleableState.On) }
                )
            }
            AnimatedVisibility(
                visible = expanded && expandable,
                enter = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(120))
            ) {
                details()
            }
        }
    }
}

@Composable
private fun CurationRowChevron(expanded: Boolean) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "local-curation-row-chevron"
    )
    Icon(
        imageVector = Icons.Filled.ExpandMore,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .size(20.dp)
            .graphicsLayer { rotationZ = rotation }
    )
}

@Composable
internal fun CurationSongLines(title: String, artist: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
    Text(
        text = artist,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** 没有可勾选的内容时，说明为什么 */
@Composable
internal fun CurationRowNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.outline,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun CurationCoverThumb(model: String?, isNew: Boolean) {
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(neriRoundedShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(24.dp)
        )
        if (!model.isNullOrBlank()) {
            AsyncImage(
                model = offlineCachedImageRequest(context = context, data = model, sizePx = 160),
                contentDescription = if (isNew) {
                    stringResource(AppR.string.local_curation_cd_cover_preview)
                } else {
                    null
                },
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

@Composable
internal fun CurationFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    if (NeriDesign.isClean) NeriChoiceChip(
        selected = selected,
        onClick = onClick,
        label = label
    ) else FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        shape = neriRoundedShape(12.dp),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
        )
    )
}

@Composable
internal fun ConfidenceChip(confidence: EditableLyricMatchConfidence) {
    val colors = MaterialTheme.colorScheme
    val (label, container, content) = when (confidence) {
        EditableLyricMatchConfidence.HIGH -> Triple(
            CoreCommonR.string.lyrics_match_confidence_high,
            colors.primaryContainer,
            colors.onPrimaryContainer
        )
        EditableLyricMatchConfidence.MEDIUM -> Triple(
            CoreCommonR.string.lyrics_match_confidence_medium,
            colors.secondaryContainer,
            colors.onSecondaryContainer
        )
        EditableLyricMatchConfidence.LOW -> Triple(
            CoreCommonR.string.lyrics_match_confidence_low,
            colors.errorContainer,
            colors.onErrorContainer
        )
    }
    CurationChip(text = stringResource(label), container = container, content = content)
}

@Composable
internal fun CurationChip(text: String, container: Color, content: Color) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = content,
        maxLines = 1,
        modifier = Modifier
            .clip(neriRoundedShape(8.dp))
            .background(container)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
internal fun CurationDetailLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 另一个可以换上的结果 */
@Composable
internal fun CurationAlternativeRow(
    title: String,
    subtitle: String,
    confidence: EditableLyricMatchConfidence,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(neriRoundedShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f))
            .clickable {
                context.performHapticFeedback()
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ConfidenceChip(confidence)
        Icon(
            imageVector = Icons.Outlined.SwapHoriz,
            contentDescription = stringResource(AppR.string.local_curation_use_alternative),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
    }
}

/** 歌词的前几行，核对是不是这首歌 */
@Composable
internal fun CurationLyricLines(lyrics: String) {
    Surface(
        shape = neriRoundedShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = localCurationLyricPreview(lyrics, LYRIC_PREVIEW_LINES).joinToString("\n"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}
