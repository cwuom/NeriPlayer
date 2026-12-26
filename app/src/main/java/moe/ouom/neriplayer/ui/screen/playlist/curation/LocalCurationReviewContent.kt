package moe.ouom.neriplayer.ui.screen.playlist.curation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun LocalCurationReviewContent(
    session: LocalCurationSession,
    onLyricSelected: (String, Boolean) -> Unit,
    onCoverSelected: (String, Boolean) -> Unit,
    onChooseAlternative: (String, Int) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onDiscard: () -> Unit,
    onApply: () -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(LocalCurationFilter.ALL) }
    var expandedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showConfirm by remember { mutableStateOf(false) }
    var writeAccessDenied by remember { mutableStateOf(false) }
    val requestWriteAccess = rememberLocalCurationWriteAccessRequester(
        songs = { session.items.filter(LocalCurationItem::hasSelection).map { it.song } },
        onGranted = {
            writeAccessDenied = false
            onApply()
        },
        onDenied = { writeAccessDenied = true }
    )
    val filtered = remember(session.items, filter) { session.items.filter { it.matches(filter) } }
    val selectableCount = session.count(LocalCurationItemPhase.READY) +
        session.count(LocalCurationItemPhase.FAILED)
    val allSelected = remember(session.items) { areAllLocalCurationProposalsSelected(session.items) }
    val sizeDelta = remember(session.items) { estimateLocalCurationBytesDelta(session.items) }
    val listMaxHeight = localCurationMaxHeight(0.48f)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (session.cancelled) {
            MiuixSettingsInlineMessage(
                message = stringResource(AppR.string.local_curation_analysis_stopped),
                isSuccess = true
            )
        }
        if (writeAccessDenied) {
            MiuixSettingsInlineMessage(
                message = stringResource(AppR.string.local_curation_write_access_denied),
                isSuccess = false,
                onClose = { writeAccessDenied = false }
            )
        }
        LocalCurationStatsRow(session)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LocalCurationFilter.entries.forEach { option ->
                val count = session.items.count { it.matches(option) }
                CurationFilterChip("${stringResource(option.labelRes())} $count", filter == option) { filter = option }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = pluralStringResource(
                    AppR.plurals.local_curation_selected_count,
                    session.selectedCount,
                    session.selectedCount
                ) + " · " + localCurationSizeDeltaText(sizeDelta),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            MiuixSettingsTextButton(
                onClick = { onSelectAll(!allSelected) },
                enabled = selectableCount > 0
            ) {
                Text(
                    stringResource(
                        if (allSelected) CoreCommonR.string.action_deselect_all else CoreCommonR.string.action_select_all
                    )
                )
            }
        }
        if (filtered.isEmpty()) {
            Text(
                text = stringResource(AppR.string.local_curation_review_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                textAlign = TextAlign.Center
            )
        } else {
            // 横幅、筛选等占用的高度随状态变化，列表只拿剩余空间，底部按钮始终完整显示
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = listMaxHeight)
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = LocalCurationItem::key) { item ->
                    LocalCurationReviewRow(
                        item = item,
                        expanded = expandedKey == item.key,
                        onToggleExpanded = {
                            expandedKey = if (expandedKey == item.key) null else item.key
                        },
                        onLyricSelected = { onLyricSelected(item.key, it) },
                        onCoverSelected = { onCoverSelected(item.key, it) },
                        onChooseAlternative = { onChooseAlternative(item.key, it) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MiuixSettingsOutlinedButton(onClick = onDiscard, modifier = Modifier.weight(1f)) {
                Text(stringResource(CoreCommonR.string.action_cancel))
            }
            MiuixSettingsButton(
                onClick = { showConfirm = true },
                enabled = session.selectedCount > 0,
                modifier = Modifier.weight(1.4f)
            ) {
                Text(
                    pluralStringResource(
                        AppR.plurals.local_curation_apply_count,
                        session.selectedCount,
                        session.selectedCount
                    )
                )
            }
        }
    }

    if (showConfirm) {
        MiuixSettingsDialog(
            onDismissRequest = { showConfirm = false },
            title = {
                Text(
                    pluralStringResource(
                        AppR.plurals.local_curation_confirm_title,
                        session.selectedCount,
                        session.selectedCount
                    )
                )
            },
            text = {
                DialogMessage(
                    stringResource(
                        AppR.string.local_curation_confirm_message,
                        localCurationSizeDeltaText(sizeDelta)
                    )
                )
            },
            confirmButton = {
                MiuixSettingsTextButton(onClick = {
                    showConfirm = false
                    requestWriteAccess()
                }) {
                    Text(stringResource(AppR.string.local_curation_confirm_write))
                }
            },
            dismissButton = {
                MiuixSettingsTextButton(onClick = { showConfirm = false }) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun LocalCurationReviewRow(
    item: LocalCurationItem,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onLyricSelected: (Boolean) -> Unit,
    onCoverSelected: (Boolean) -> Unit,
    onChooseAlternative: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val selectable = item.phase == LocalCurationItemPhase.READY || item.phase == LocalCurationItemPhase.FAILED
    val hasDetails = item.lyric != null || item.cover != null
    CurationReviewRowFrame(
        highlighted = item.hasSelection,
        expandable = hasDetails,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        selection = item.selectionState(),
        selectable = selectable && hasDetails,
        onSelect = { select ->
            if (item.lyric != null) onLyricSelected(select)
            if (item.cover != null) onCoverSelected(select)
        },
        modifier = modifier,
        cover = {
            CurationCoverThumb(
                model = item.cover?.prepared?.reference ?: item.song.customCoverUrl ?: item.song.coverUrl,
                isNew = item.cover != null
            )
        },
        summary = {
            CurationSongLines(item.song.displayName(), item.song.displayArtist())
            if (hasDetails) CurationProposalChips(item) else CurationRowNote(localCurationItemStatus(item))
        },
        details = {
            CurationProposalDetails(
                item = item,
                enabled = selectable,
                onLyricSelected = onLyricSelected,
                onCoverSelected = onCoverSelected,
                onChooseAlternative = onChooseAlternative
            )
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurationProposalChips(item: LocalCurationItem) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        item.lyric?.let { lyric ->
            CurationChip(
                text = stringResource(AppR.string.local_curation_section_lyrics) + " · " +
                    lyricOriginLabel(lyric),
                container = MaterialTheme.colorScheme.surfaceContainerHighest,
                content = MaterialTheme.colorScheme.onSurface
            )
            if (lyric.origin == LocalCurationLyricOrigin.ONLINE) ConfidenceChip(lyric.confidence)
            if (lyric.hasWordTiming) {
                CurationChip(
                    text = stringResource(CoreCommonR.string.lyrics_match_word_timed),
                    container = MaterialTheme.colorScheme.tertiaryContainer,
                    content = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
        item.cover?.let { cover ->
            CurationChip(
                text = stringResource(AppR.string.local_curation_section_cover) + " · " +
                    coverOriginLabel(cover),
                container = MaterialTheme.colorScheme.surfaceContainerHighest,
                content = MaterialTheme.colorScheme.onSurface
            )
        }
        if (item.phase == LocalCurationItemPhase.FAILED) {
            CurationChip(
                text = localCurationItemStatus(item),
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

@Composable
private fun CurationProposalDetails(
    item: LocalCurationItem,
    enabled: Boolean,
    onLyricSelected: (Boolean) -> Unit,
    onCoverSelected: (Boolean) -> Unit,
    onChooseAlternative: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item.lyric?.let { current ->
            AnimatedContent(
                targetState = current,
                transitionSpec = { fadeIn(tween(220)).togetherWith(fadeOut(tween(120))) },
                label = "local-curation-lyric-proposal"
            ) { lyric ->
                CurationLyricPreview(lyric)
            }
            if (item.lyricAlternatives.isNotEmpty() && enabled) {
                CurationAlternatives(item.lyricAlternatives, onChooseAlternative)
            }
            CurationSwitchRow(
                title = stringResource(AppR.string.local_curation_apply_lyric),
                description = null,
                checked = item.applyLyric,
                onCheckedChange = onLyricSelected,
                enabled = enabled
            )
        }
        item.cover?.let { cover ->
            CurationSwitchRow(
                title = stringResource(AppR.string.local_curation_apply_cover),
                description = stringResource(
                    AppR.string.local_curation_cover_detail,
                    cover.prepared.width,
                    cover.prepared.height,
                    formatFileSize(cover.prepared.byteSize.toLong())
                ),
                checked = item.applyCover,
                onCheckedChange = onCoverSelected,
                enabled = enabled
            )
        }
    }
}

@Composable
private fun CurationAlternatives(
    alternatives: List<LocalCurationLyricProposal>,
    onChoose: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CurationDetailLabel(stringResource(AppR.string.local_curation_alternatives))
        alternatives.forEachIndexed { index, alternative ->
            CurationAlternativeRow(
                title = "${alternative.matchedTitle} - ${alternative.matchedArtist}",
                subtitle = lyricOriginLabel(alternative),
                confidence = alternative.confidence,
                onClick = { onChoose(index) }
            )
        }
    }
}

@Composable
private fun CurationLyricPreview(lyric: LocalCurationLyricProposal) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (lyric.origin == LocalCurationLyricOrigin.ONLINE) {
            Text(
                text = stringResource(
                    AppR.string.local_curation_matched_as,
                    lyric.matchedTitle,
                    lyric.matchedArtist
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (lyric.timelineFit == EditableLyricTimelineFit.FITS) {
            Text(
                text = stringResource(AppR.string.local_curation_timeline_fit),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        CurationLyricLines(lyric.lyrics)
    }
}

private fun LocalCurationItem.selectionState(): ToggleableState {
    val wanted = listOfNotNull(lyric?.let { applyLyric }, cover?.let { applyCover })
    return when {
        wanted.isEmpty() || wanted.none { it } -> ToggleableState.Off
        wanted.all { it } -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
}

private fun LocalCurationFilter.labelRes(): Int = when (this) {
    LocalCurationFilter.ALL -> AppR.string.local_curation_filter_all
    LocalCurationFilter.READY -> AppR.string.local_curation_filter_ready
    LocalCurationFilter.ATTENTION -> AppR.string.local_curation_filter_attention
    LocalCurationFilter.SKIPPED -> AppR.string.local_curation_filter_skipped
}
