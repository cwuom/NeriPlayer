package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.nowplaying.lyrics/NowPlayingLyricsEditor
 */

import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet
import moe.ouom.neriplayer.ui.component.control.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.platform.lyrics.matching.editableLyricMatchResultComparator
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriSearchFieldColors
import moe.ouom.neriplayer.ui.theme.neriInputFieldShape
import moe.ouom.neriplayer.util.format.formatDuration

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricMatchResultsSheet(
    query: String,
    onQueryChange: (String) -> Unit,
    results: List<RankedEditableLyricMatch>,
    isLoading: Boolean,
    errorMessage: String?,
    hasSearched: Boolean,
    selectedSources: Set<EditableLyricMatchSource>,
    onSourceToggle: (EditableLyricMatchSource) -> Unit,
    onSearch: (String) -> Unit,
    onApply: (RankedEditableLyricMatch) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = false
    ) {
        LyricMatchResultsContent(
            query, onQueryChange, results, isLoading, errorMessage, hasSearched,
            selectedSources, onSourceToggle, onSearch, onApply, onDismiss
        )
    }
}

private val LyricMatchPinnedControlsMinHeight = 560.dp

internal fun shouldScrollWholeLyricMatchContent(availableHeight: Dp, fontScale: Float): Boolean =
    availableHeight < LyricMatchPinnedControlsMinHeight * fontScale.coerceAtLeast(1f)

@Composable
internal fun LyricMatchResultsContent(
    query: String,
    onQueryChange: (String) -> Unit,
    results: List<RankedEditableLyricMatch>,
    isLoading: Boolean,
    errorMessage: String?,
    hasSearched: Boolean,
    selectedSources: Set<EditableLyricMatchSource>,
    onSourceToggle: (EditableLyricMatchSource) -> Unit,
    onSearch: (String) -> Unit,
    onApply: (RankedEditableLyricMatch) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val wholeContentScrollState = rememberScrollState()
    val resultListState = rememberLazyListState()
    val fontScale = LocalDensity.current.fontScale
    val queryPresentation = resolveLyricMatchQueryPresentation(query, isLoading, selectedSources)
    val queryActions = LyricMatchQueryActions(onQueryChange, onSearch, query)
    val feedback = resolveLyricMatchFeedbackPresentation(isLoading, errorMessage, hasSearched, results.isEmpty())
    val hasFeedback = feedback.items.isNotEmpty()
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().testTag("lyrics-match-layout")
            .bottomSheetScrollGuard(allowDownwardToParent = { false })
            .windowInsetsPadding(WindowInsets.navigationBars)
            .imePadding()
    ) {
        // 短视窗或长错误信息时整页滚动，来源和查询区也能滚到；停靠键盘压缩视窗会切换这两种布局，
        // 查询框必须保持同一组合位置，否则输入框被重建、焦点丢失，键盘弹出后立即收起（#496）
        val scrollWholeContent = shouldScrollWholeLyricMatchContent(maxHeight, fontScale) || errorMessage != null
        Column(
            modifier = Modifier.align(Alignment.TopCenter)
                .widthIn(max = LyricsEditorContentMaxWidth).fillMaxSize()
                .then(
                    if (scrollWholeContent) {
                        Modifier.testTag("lyrics-match-scroll").verticalScroll(wholeContentScrollState)
                    } else Modifier
                )
                .padding(
                    horizontal = if (scrollWholeContent) 16.dp else 24.dp,
                    vertical = if (scrollWholeContent) 8.dp else 16.dp
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LyricMatchHeader(onDismiss)
            LyricMatchSources(selectedSources, isLoading, onSourceToggle)
            LyricMatchQuery(queryPresentation, queryActions)
            if (hasFeedback) LyricMatchFeedback(feedback)
            if (scrollWholeContent) {
                // 候选数量有上限，整页滚动时直接排进同一列；懒列表无法在无界高度内测量
                results.forEach { result ->
                    key(lyricMatchResultKey(result)) {
                        LyricMatchResultCard(result, onClick = { onApply(result) })
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).testTag("lyrics-match-results"),
                    state = resultListState,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(results, key = ::lyricMatchResultKey) { result ->
                        LyricMatchResultCard(result, onClick = { onApply(result) })
                    }
                }
            }
        }
    }
}

private fun lyricMatchResultKey(result: RankedEditableLyricMatch): String =
    "${result.candidate.source}:${result.candidate.id}:${result.candidate.lyrics.hashCode()}"

@Composable
private fun LyricMatchHeader(onDismiss: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("lyrics-match-header"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(CoreCommonR.string.lyrics_match_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        HapticTextButton(onClick = onDismiss, modifier = Modifier.testTag("lyrics-match-cancel")) {
            Text(stringResource(CoreCommonR.string.action_cancel), maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LyricMatchSources(
    selectedSources: Set<EditableLyricMatchSource>,
    isLoading: Boolean,
    onSourceToggle: (EditableLyricMatchSource) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(CoreCommonR.string.lyrics_match_sources),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            lyricMatchSelectableSources.forEach { source ->
                NeriChoiceChip(
                    selected = source in selectedSources,
                    onClick = { onSourceToggle(source) },
                    enabled = !isLoading,
                    modifier = Modifier.testTag("lyrics-match-source-${source.name}"),
                    multiSelect = true,
                    label = stringResource(source.stringResId())
                )
            }
        }
    }
}

private class LyricMatchQueryActions(
    val onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    query: String
) {
    val onSubmit: () -> Unit = { onSearch(query) }
    // IME 提交由匹配 owner 校验，不能套用按钮禁用规则
    val onImeSubmit: KeyboardActionScope.() -> Unit = { onSubmit() }
}

@Composable
private fun LyricMatchQuery(presentation: LyricMatchQueryPresentation, actions: LyricMatchQueryActions) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = presentation.query,
            onValueChange = actions.onQueryChange,
            shape = neriInputFieldShape(),
            colors = neriSearchFieldColors(),
            modifier = Modifier.weight(1f).testTag("lyrics-match-query"),
            label = { Text(stringResource(CoreCommonR.string.lyrics_match_keyword)) },
            placeholder = { Text(stringResource(CoreCommonR.string.lyrics_match_keyword_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = actions.onImeSubmit)
        )
        HapticTextButton(
            onClick = actions.onSubmit,
            modifier = Modifier.testTag("lyrics-match-search"),
            enabled = presentation.searchEnabled,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(CoreCommonR.string.lyrics_match_search), maxLines = 1)
        }
    }
}

@Composable
private fun LyricMatchFeedback(presentation: LyricMatchFeedbackPresentation) {
    val slots = LyricMatchFeedbackSlots(presentation.errorMessage)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        presentation.items.forEach { slots.content.getValue(it)() }
    }
}

private class LyricMatchFeedbackSlots(errorMessage: String?) {
    val content: Map<LyricMatchFeedbackKind, @Composable () -> Unit> = mapOf(
        LyricMatchFeedbackKind.LOADING to {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = stringResource(CoreCommonR.string.lyrics_match_loading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("lyrics-match-loading")
            )
        },
        LyricMatchFeedbackKind.ERROR to {
            Text(checkNotNull(errorMessage), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("lyrics-match-error"))
        },
        LyricMatchFeedbackKind.EMPTY to {
            Text(stringResource(CoreCommonR.string.lyrics_match_empty), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lyrics-match-empty"))
        }
    )
}

@Composable
private fun LyricMatchResultCard(
    result: RankedEditableLyricMatch,
    onClick: () -> Unit
) {
    val candidate = result.candidate
    val shape = if (NeriDesign.isClean) NeriDesign.tokens.cardShape else MaterialTheme.shapes.medium
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lyrics-match-result-${candidate.id}")
            .clip(shape)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (NeriDesign.isClean) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
        ),
        shape = shape
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = candidate.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = candidate.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildLyricMatchMetaText(result),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun buildLyricMatchMetaText(result: RankedEditableLyricMatch): String {
    return listOfNotNull(
        stringResource(result.candidate.source.stringResId()),
        lyricMatchWordTimingLabel(result),
        lyricMatchDurationLabel(result.candidate.durationMs),
        lyricMatchDurationDeltaLabel(result.durationDeltaMs),
        stringResource(CoreCommonR.string.lyrics_match_score, result.score),
        stringResource(result.confidence.stringResId())
    ).joinToString(" · ")
}

@Composable
private fun lyricMatchWordTimingLabel(result: RankedEditableLyricMatch): String? =
    if (result.hasWordTiming) stringResource(CoreCommonR.string.lyrics_match_word_timed) else null

private fun lyricMatchDurationLabel(durationMs: Long): String? =
    if (durationMs > 0L) formatDuration(durationMs) else null

@Composable
private fun lyricMatchDurationDeltaLabel(deltaMs: Long?): String? =
    deltaMs?.let { stringResource(CoreCommonR.string.lyrics_match_duration_delta, formatDuration(it)) }

internal fun EditableLyricMatchConfidence.stringResId(): Int = when (this) {
    EditableLyricMatchConfidence.HIGH -> CoreCommonR.string.lyrics_match_confidence_high
    EditableLyricMatchConfidence.MEDIUM -> CoreCommonR.string.lyrics_match_confidence_medium
    EditableLyricMatchConfidence.LOW -> CoreCommonR.string.lyrics_match_confidence_low
}

internal fun defaultEditableLyricsMatchKeyword(song: SongItem): String {
    return listOf(
        song.customName ?: song.name,
        song.customArtist ?: song.artist
    ).filter { it.isNotBlank() }
        .joinToString(" ")
}

internal fun filterCachedLyricMatchResults(
    resultsBySource: Map<EditableLyricMatchSource, List<RankedEditableLyricMatch>>,
    selectedSources: Set<EditableLyricMatchSource>,
    preferWordTimedLyrics: Boolean = true
): List<RankedEditableLyricMatch> {
    if (selectedSources.isEmpty()) {
        return emptyList()
    }
    return lyricMatchSelectableSources.asSequence()
        .filter { it in selectedSources }
        .flatMap { source -> resultsBySource[source].orEmpty().asSequence() }
        .sortedWith(
            editableLyricMatchResultComparator(
                sourceRank = { source ->
                    val index = lyricMatchSelectableSources.indexOf(source)
                    if (index >= 0) lyricMatchSelectableSources.size - index else 0
                },
                sourceFallbackRank = lyricMatchSelectableSources::indexOf,
                preferWordTimed = preferWordTimedLyrics
            )
        )
        .toList()
}

private val lyricMatchSelectableSources = listOf(
    EditableLyricMatchSource.KUGOU,
    EditableLyricMatchSource.CLOUD_MUSIC,
    EditableLyricMatchSource.QQ_MUSIC,
    EditableLyricMatchSource.LRCLIB,
    EditableLyricMatchSource.AMLL_TTML,
    EditableLyricMatchSource.YOUTUBE_MUSIC
)

internal fun EditableLyricMatchSource.stringResId(): Int {
    return when (this) {
        EditableLyricMatchSource.KUGOU -> CoreCommonR.string.lyrics_match_source_kugou
        EditableLyricMatchSource.CLOUD_MUSIC -> CoreCommonR.string.lyrics_match_source_cloud_music
        EditableLyricMatchSource.QQ_MUSIC -> CoreCommonR.string.lyrics_match_source_qq_music
        EditableLyricMatchSource.AMLL_TTML -> CoreCommonR.string.lyrics_match_source_amll_ttml
        EditableLyricMatchSource.LRCLIB -> CoreCommonR.string.lyrics_match_source_lrclib
        EditableLyricMatchSource.YOUTUBE_MUSIC -> CoreCommonR.string.lyrics_match_source_youtube_music
    }
}
