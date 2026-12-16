package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportDraft
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportFormat
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSegmentedTabs
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState

private const val PREVIEW_ENTRY_COUNT = 4
private val digitRun = Regex("\\d+")
private val orderChoices = listOf(
    PlaylistImportOrder.AUTO,
    PlaylistImportOrder.TITLE_FIRST,
    PlaylistImportOrder.ARTIST_FIRST
)

/** 把「42 首歌」里的数字放大，其余文字保持原样，各语言的语序都不用管 */
internal fun emphasizeDigits(text: String, digits: SpanStyle): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    digitRun.findAll(text).forEach { match ->
        append(text.substring(cursor, match.range.first))
        withStyle(digits) { append(match.value) }
        cursor = match.range.last + 1
    }
    append(text.substring(cursor))
}

/** 粘贴后立刻给出的识别结果：格式、数量、前几首的拆分效果 */
@Composable
internal fun PlaylistImportDetectedCard(
    state: PlaylistImportUiState,
    onOrderChange: (PlaylistImportOrder) -> Unit,
    onFirstLineIsSongChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val draft = state.draft
    ImportPanel(
        modifier = modifier,
        border = null,
        background = Brush.linearGradient(
            listOf(colors.primary.copy(alpha = 0.12f), colors.tertiary.copy(alpha = 0.06f))
        )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(AppR.string.playlist_import_detected_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                modifier = Modifier.weight(1f)
            )
            if (state.parsing) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else if (!draft.isEmpty) {
                ImportPill(text = stringResource(draft.format.labelRes()), tint = colors.primary)
            }
        }
        AnimatedContent(
            targetState = draft,
            transitionSpec = { fadeIn(tween(200)).togetherWith(fadeOut(tween(120))) },
            label = "playlist-import-detected"
        ) { current ->
            if (current.isEmpty) {
                Text(
                    text = stringResource(
                        if (state.parsing) AppR.string.playlist_import_parsing else AppR.string.playlist_import_detected_empty
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            } else {
                DetectedDraft(current)
            }
        }
        LeadingLineSwitch(state = state, onFirstLineIsSongChange = onFirstLineIsSongChange)
        if (draft.format == PlaylistImportFormat.PLAIN_TEXT && draft.entries.any { it.artist.isNotBlank() }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(AppR.string.playlist_import_order_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant
                )
                MiuixSettingsSegmentedTabs(
                    labels = listOf(
                        stringResource(AppR.string.playlist_import_order_auto),
                        stringResource(AppR.string.playlist_import_order_title_first),
                        stringResource(AppR.string.playlist_import_order_artist_first)
                    ),
                    selectedIndex = orderChoices.indexOf(state.order).coerceAtLeast(0),
                    onSelectedIndexChange = { onOrderChange(orderChoices[it]) }
                )
            }
        }
    }
}

/**
 * 第一行被猜成歌单名时把这件事说出来，并给一个改判的入口：猜错了就会少导一首歌，不能悄悄地猜。
 * 改判之后这一行还在，随时能改回去。
 */
@Composable
private fun LeadingLineSwitch(state: PlaylistImportUiState, onFirstLineIsSongChange: (Boolean) -> Unit) {
    val leadingTitle = state.draft.leadingTitle
    if (leadingTitle == null && !state.firstLineIsSong) return
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = if (leadingTitle != null) {
                stringResource(AppR.string.playlist_import_leading_title_used, leadingTitle)
            } else {
                stringResource(AppR.string.playlist_import_leading_song_used)
            },
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        ImportSoftButton(
            text = stringResource(
                if (leadingTitle != null) {
                    AppR.string.playlist_import_leading_title_as_song
                } else {
                    AppR.string.playlist_import_leading_song_as_title
                }
            ),
            onClick = { onFirstLineIsSongChange(leadingTitle != null) },
            height = 36.dp
        )
    }
}

@Composable
private fun DetectedDraft(draft: PlaylistImportDraft) {
    val colors = MaterialTheme.colorScheme
    val songCount = draft.entries.size
    val linkCount = draft.links.size
    val linkText = if (linkCount > 0) {
        pluralStringResource(AppR.plurals.playlist_import_link_count, linkCount, linkCount)
    } else {
        null
    }
    val headline = if (songCount > 0) {
        pluralStringResource(AppR.plurals.playlist_import_song_count, songCount, songCount)
    } else {
        linkText.orEmpty()
    }
    val notes = listOfNotNull(
        linkText.takeIf { songCount > 0 },
        draft.duplicateCount.takeIf { it > 0 }?.let {
            pluralStringResource(AppR.plurals.playlist_import_duplicate_count, it, it)
        }
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        draft.name?.let { name ->
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = emphasizeDigits(
                headline,
                SpanStyle(fontSize = 40.sp, fontWeight = FontWeight.Bold, color = colors.primary, letterSpacing = (-1).sp)
            ),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface
        )
        if (notes.isNotEmpty()) {
            Text(
                text = notes.joinToString(" · "),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant
            )
        }
        if (draft.truncatedCount > 0) {
            Text(
                text = pluralStringResource(
                    AppR.plurals.playlist_import_truncated_count,
                    draft.truncatedCount,
                    draft.truncatedCount
                ),
                style = MaterialTheme.typography.labelLarge,
                color = colors.error
            )
        }
        if (songCount > 0) DetectedPreview(draft.entries)
        if (linkText != null) {
            Text(
                text = stringResource(AppR.string.playlist_import_link_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DetectedPreview(entries: List<PlaylistImportEntry>) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(importPreviewColor())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        entries.take(PREVIEW_ENTRY_COUNT).forEachIndexed { index, entry -> DetectedEntryLine(index + 1, entry) }
        val more = entries.size - PREVIEW_ENTRY_COUNT
        if (more > 0) {
            Text(
                text = pluralStringResource(AppR.plurals.playlist_import_more_count, more, more),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun importPreviewColor(): Color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)

/** 歌名加粗、歌手变淡靠右，拆错了一眼就能看出来 */
@Composable
private fun DetectedEntryLine(position: Int, entry: PlaylistImportEntry) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = position.toString().padStart(2, '0'),
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = colors.primary.copy(alpha = 0.7f)
        )
        Text(
            text = entry.title.ifBlank { entry.raw },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (entry.artist.isNotBlank()) {
            Text(
                text = entry.artist,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = 150.dp)
            )
        }
    }
}

private fun PlaylistImportFormat.labelRes(): Int = when (this) {
    PlaylistImportFormat.EMPTY, PlaylistImportFormat.PLAIN_TEXT -> AppR.string.playlist_import_format_plain
    PlaylistImportFormat.TABLE -> AppR.string.playlist_import_format_table
    PlaylistImportFormat.JSON -> AppR.string.playlist_import_format_json
    PlaylistImportFormat.LX_MUSIC -> AppR.string.playlist_import_format_lx
    PlaylistImportFormat.M3U -> AppR.string.playlist_import_format_m3u
    PlaylistImportFormat.SHARE_LINK -> AppR.string.playlist_import_format_link
}
