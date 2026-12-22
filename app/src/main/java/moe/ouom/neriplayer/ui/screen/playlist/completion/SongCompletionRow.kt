package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.ui.component.common.swapText
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.playlist.curation.ConfidenceChip
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationChip
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.R as AppR

/** 核对列表里的一首歌：显示的就是保存以后的样子，勾选一变，歌名和封面当场跟着变 */
@Composable
internal fun SongCompletionRow(
    item: SongCompletionItem,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    coordinator: SongCompletionCoordinator,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val open = expanded && item.reviewable
    val fill = animateColorAsState(
        when {
            item.hasSelection -> colors.primaryContainer.copy(alpha = if (open) 0.5f else 0.4f)
            open -> colors.surfaceContainerHigh
            else -> colors.surfaceContainerHigh.copy(alpha = 0.45f)
        }, NeriMotion.smooth(), "row-fill"
    )
    val corner = animateDpAsState(if (open) 26.dp else 18.dp, NeriMotion.smooth(), "row-corner")
    Column(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                shape = RoundedCornerShape(corner.value)
                clip = true
            }
            .drawBehind { drawRect(fill.value) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = item.reviewable) {
                    context.performHapticFeedback()
                    onToggleExpanded()
                }
                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CompletionCover(item.song.shownCover(), item.newCoverUrl.takeIf { SongCompletionPart.COVER in item.selected }, size = 52.dp)
            RowSummary(item, Modifier.weight(1f))
            if (item.reviewable) RowChevron(open)
            RowSelection(item) { coordinator.setSelected(item.key, it) }
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(NeriMotion.smooth(), expandFrom = Alignment.Top) + fadeIn(tween(240, delayMillis = 60)),
            exit = shrinkVertically(NeriMotion.smooth(), shrinkTowards = Alignment.Top) + fadeOut(tween(120))
        ) { SongCompletionDetails(item, coordinator) }
    }
}

@Composable
private fun RowChevron(open: Boolean) {
    val turn = animateFloatAsState(if (open) 180f else 0f, NeriMotion.smooth(), label = "row-chevron")
    Icon(
        imageVector = Icons.Filled.ExpandMore,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .size(20.dp)
            .graphicsLayer { rotationZ = turn.value }
    )
}

/** 找到了的可以勾选，其余只标出结果 */
@Composable
private fun RowSelection(item: SongCompletionItem, onSelect: (Boolean) -> Unit) {
    val context = LocalContext.current
    val state = item.selectionState()
    val selectable = item.phase == SongCompletionPhase.READY && item.offered.isNotEmpty()
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .then(
                if (!selectable) Modifier else Modifier.triStateToggleable(state, role = Role.Checkbox) {
                    context.performHapticFeedback()
                    onSelect(state != ToggleableState.On)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selectable) {
            DrawnCheck(checked = state != ToggleableState.Off, partial = state == ToggleableState.Indeterminate, size = 22.dp)
        } else PhaseMark(item.phase, drawIn = false)
    }
}

internal fun SongCompletionItem.selectionState(): ToggleableState = when {
    selected.isEmpty() -> ToggleableState.Off
    selected.containsAll(offered) -> ToggleableState.On
    else -> ToggleableState.Indeterminate
}

/** 要换掉歌名时下面写着原来的标题；没打算换时写着找到的是哪一首 */
@Composable
private fun RowSummary(item: SongCompletionItem, modifier: Modifier) {
    val ready = item.phase == SongCompletionPhase.READY
    val names = item.newNames.takeIf { ready && SongCompletionPart.NAMES in item.selected }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RowLine(names?.title ?: item.song.displayName(), RowLineRole.TITLE)
        RowLine(names?.artist ?: item.song.displayArtist(), RowLineRole.ARTIST)
        val note = when {
            names != null -> stringResource(AppR.string.song_completion_original_title, item.song.displayName())
            item.hasOtherTracks -> stringResource(AppR.string.song_completion_other_tracks)
            !ready || SongCompletionPart.NAMES in item.offered -> songCompletionStatus(item)
            else -> null
        }
        if (note != null) RowLine(note, RowLineRole.NOTE)
        if (ready) RowChips(item)
    }
}

private enum class RowLineRole { TITLE, ARTIST, NOTE }

@Composable
private fun RowLine(text: String, role: RowLineRole) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    AnimatedContent(targetState = text, transitionSpec = { swapText() }, label = "row-line") { shown ->
        Text(
            text = shown,
            style = when (role) {
                RowLineRole.TITLE -> type.bodyLarge
                RowLineRole.ARTIST -> type.bodySmall
                RowLineRole.NOTE -> type.labelSmall
            },
            color = when (role) {
                RowLineRole.TITLE -> colors.onSurface
                RowLineRole.ARTIST -> colors.onSurfaceVariant
                RowLineRole.NOTE -> colors.outline
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RowChips(item: SongCompletionItem) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        item.offered.forEach { PartChip(it, selected = it in item.selected) }
        if (SongCompletionPart.LYRICS in item.offered && (item.timed != null || item.chosenLyrics?.hasWordTiming == true)) {
            CurationChip(stringResource(CoreCommonR.string.lyrics_match_word_timed), colors.tertiaryContainer, colors.onTertiaryContainer)
        }
        // 有把握是常态，只标出需要留意的
        item.shownConfidence().takeIf { it != EditableLyricMatchConfidence.HIGH }?.let { ConfidenceChip(it) }
    }
}

/** 会保存的部分亮着，不保存的暗下去 */
@Composable
private fun PartChip(part: SongCompletionPart, selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    val fill = animateColorAsState(
        if (selected) colors.primary.copy(alpha = 0.14f) else colors.onSurface.copy(alpha = 0.05f), NeriMotion.smooth(), "chip-fill"
    )
    val content by animateColorAsState(if (selected) colors.primary else colors.outline, NeriMotion.smooth(), "chip-content")
    Text(
        text = stringResource(part.shortLabel),
        style = MaterialTheme.typography.labelSmall,
        color = content,
        maxLines = 1,
        modifier = Modifier
            .clip(neriRoundedShape(8.dp))
            .drawBehind { drawRect(fill.value) }
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

/** 几部分里最没把握的那一个；歌词和歌声对上过就不用再看它 */
internal fun SongCompletionItem.shownConfidence(): EditableLyricMatchConfidence = minOf(
    track?.confidence ?: EditableLyricMatchConfidence.HIGH,
    chosenLyrics?.confidence?.takeIf { SongCompletionPart.LYRICS in offered && timed == null } ?: EditableLyricMatchConfidence.HIGH
)
