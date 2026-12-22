package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.component.common.SwappingText
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationFilterChip
import moe.ouom.neriplayer.ui.screen.playlist.curation.localCurationMaxHeight
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun SongCompletionReviewContent(session: SongCompletionSession, coordinator: SongCompletionCoordinator) {
    var filter by rememberSaveable { mutableStateOf(SongCompletionFilter.ALL) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (session.cancelled) {
            MiuixSettingsInlineMessage(message = stringResource(AppR.string.song_completion_stopped), isSuccess = true)
        }
        SongCompletionFilters(session, filter) { filter = it }
        SelectionBar(session, coordinator::setAllSelected)
        ReviewList(session, filter, coordinator)
        Text(
            text = stringResource(AppR.string.song_completion_save_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 换筛选时留下的歌滑到新位置，其余淡入淡出；一次只展开一首 */
@Composable
private fun ColumnScope.ReviewList(session: SongCompletionSession, filter: SongCompletionFilter, coordinator: SongCompletionCoordinator) {
    var expandedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = remember(session.items, filter) { session.items.filter { it.matches(filter) } }
    val list = rememberLazyListState()
    KeepExpandedInView(list, expandedKey)
    val placement = if (slidesAfter(filter)) NeriMotion.smooth(IntOffset.VisibilityThreshold) else null
    AnimatedContent(
        targetState = shown.isEmpty(),
        modifier = Modifier.weight(1f, fill = false),
        transitionSpec = { fadeIn(tween(200)).togetherWith(fadeOut(tween(110))) },
        label = "review-empty"
    ) { empty ->
        if (empty) EmptyFilter() else LazyColumn(
            state = list,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = localCurationMaxHeight(0.52f))
                .scrollEdgeFade(list),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(shown, key = SongCompletionItem::key) { item ->
                SongCompletionRow(
                    item = item,
                    expanded = expandedKey == item.key,
                    onToggleExpanded = { expandedKey = item.key.takeIf { it != expandedKey } },
                    coordinator = coordinator,
                    modifier = Modifier.animateItem(
                        fadeInSpec = tween(220),
                        placementSpec = placement,
                        fadeOutSpec = tween(120)
                    )
                )
            }
        }
    }
}

/** 只有刚换过筛选时行才滑动；展开时下面的行要紧跟着让开，慢半拍就会叠在一起 */
@Composable
private fun slidesAfter(filter: SongCompletionFilter): Boolean {
    var settled by remember { mutableStateOf(filter) }
    LaunchedEffect(filter) {
        delay(SLIDING_MS)
        settled = filter
    }
    return settled != filter
}

/** 展开的那一行长出列表底部时跟着往上推；用户自己一滑就不再管 */
@Composable
private fun KeepExpandedInView(list: LazyListState, key: String?) {
    LaunchedEffect(key) {
        if (key == null) return@LaunchedEffect
        withTimeoutOrNull(EXPANDING_MS) {
            snapshotFlow {
                val layout = list.layoutInfo
                layout.visibleItemsInfo.firstOrNull { it.key == key }?.let { rowOverflow(it.offset, it.size, layout.viewportEndOffset) } ?: 0
            }.collect { if (it > 0) list.scrollBy(it.toFloat()) }
        }
    }
}

/** 还差多少才能露出整行；比列表还高的行只推到顶，标题不能被推出去 */
internal fun rowOverflow(top: Int, height: Int, viewportEnd: Int): Int = (top + height - viewportEnd).coerceIn(0, top.coerceAtLeast(0))

@Composable
private fun SongCompletionFilters(session: SongCompletionSession, selected: SongCompletionFilter, onSelect: (SongCompletionFilter) -> Unit) {
    val counts = remember(session.items) { SongCompletionFilter.entries.associateWith { option -> session.items.count { it.matches(option) } } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SongCompletionFilter.entries.forEach { option ->
            CurationFilterChip("${stringResource(option.label)} ${counts[option]}", selected == option) { onSelect(option) }
        }
    }
}

@Composable
private fun SelectionBar(session: SongCompletionSession, onSelectAll: (Boolean) -> Unit) {
    val allSelected = remember(session.items) {
        session.items.none { it.phase == SongCompletionPhase.READY && it.selected != it.offered }
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RollingText(
            text = pluralStringResource(AppR.plurals.local_curation_selected_count, session.selectedCount, session.selectedCount),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        MiuixSettingsTextButton(onClick = { onSelectAll(!allSelected) }, enabled = session.count(SongCompletionPhase.READY) > 0) {
            SwappingText(
                text = stringResource(if (allSelected) CoreCommonR.string.action_deselect_all else CoreCommonR.string.action_select_all),
                style = LocalTextStyle.current,
                color = LocalContentColor.current
            )
        }
    }
}

@Composable
private fun EmptyFilter() {
    Text(
        text = stringResource(AppR.string.local_curation_review_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        textAlign = TextAlign.Center
    )
}

private val SongCompletionFilter.label: Int
    @StringRes get() = when (this) {
        SongCompletionFilter.ALL -> AppR.string.local_curation_filter_all
        SongCompletionFilter.READY -> AppR.string.song_completion_filter_ready
        SongCompletionFilter.ATTENTION -> AppR.string.local_curation_filter_attention
        SongCompletionFilter.REST -> AppR.string.song_completion_filter_rest
    }

private const val EXPANDING_MS = 900L
private const val SLIDING_MS = 600L
