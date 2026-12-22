package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.SearchOff
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.component.common.swapText
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationFinishedBadge
import moe.ouom.neriplayer.ui.screen.playlist.curation.PhaseIcon
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun SongCompletionProgressContent(session: SongCompletionSession, saving: Boolean, coordinator: SongCompletionCoordinator) {
    val filter = if (saving) SongCompletionFilter.ALL else session.filter
    val shown = remember(session.items, session.recent, filter) { session.itemsIn(filter).filter { !saving || it.hasSelection } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ProgressCard(session, saving, coordinator::setParallelism)
        if (!saving) SongCompletionFilters(session, coordinator::show)
        LiveList(shown, filter, saving, rows = session.stepTotal.coerceAtMost(LIVE_ROWS))
    }
}

@Composable
private fun ProgressCard(session: SongCompletionSession, saving: Boolean, onParallelismChange: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.titleMedium
    Surface(shape = neriRoundedShape(20.dp), color = colors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RollingText(
                    text = stringResource(
                        if (saving) AppR.string.song_completion_saving else AppR.string.song_completion_analyzing,
                        session.doneCount, session.stepTotal
                    ),
                    style = style,
                    modifier = Modifier.weight(1f)
                )
                RollingText("${(session.progress * 100).roundToInt()}%", style, color = colors.primary)
            }
            OutcomeBar(session, saving)
            if (!saving) {
                SongCompletionStats(session)
                SongCompletionParallelism(session.options.parallelism, onParallelismChange)
            }
        }
    }
}

/** 进度条按结果分段：找到的、本来就完整的、没找到的，末尾浅色的一段是还在处理的 */
@Composable
private fun OutcomeBar(session: SongCompletionSession, saving: Boolean) {
    val colors = MaterialTheme.colorScheme
    val total = session.stepTotal.coerceAtLeast(1).toFloat()
    val segments = if (saving) listOf(
        session.savedThisRound to colors.primary, session.failedCount to colors.error, session.workingCount to colors.primary.copy(alpha = 0.3f)
    ) else listOf(
        session.count(SongCompletionPhase.READY) to colors.primary,
        session.count(SongCompletionPhase.COMPLETE) to colors.tertiary,
        session.count(SongCompletionPhase.NO_MATCH) to colors.outline,
        session.workingCount + session.count(SongCompletionPhase.WAITING) to colors.primary.copy(alpha = 0.3f)
    )
    val shares = segments.map { (count, _) -> animateFloatAsState(count / total, NeriMotion.smooth(), label = "outcome-share") }
    val track = colors.surfaceContainerHighest
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(CircleShape)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(session.progress, 0f..1f) }
    ) {
        drawRect(track)
        scale(scaleX = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, scaleY = 1f) {
            var start = 0f
            segments.forEachIndexed { index, (_, color) ->
                val width = size.width * shares[index].value.coerceAtLeast(0f)
                if (width > 0.5f) drawRect(color, Offset(start, 0f), Size(width, size.height))
                start += width
            }
        }
    }
}

/**
 * 新开始的从最上面进来，做完的往下沉；可以往下翻着看全部
 *
 * 高度固定，歌进进出出、换着分类看时面板不会跟着跳
 */
@Composable
private fun ColumnScope.LiveList(items: List<SongCompletionItem>, filter: SongCompletionFilter, saving: Boolean, rows: Int) {
    val state = rememberLazyListState()
    // 列表默认跟着原来的第一行走：停在顶上时新来的会被挡住，往下翻时那一行一动就跟着跳
    SideEffect { if (!state.isScrollInProgress) state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) }
    LaunchedEffect(filter) { state.scrollToItem(0) }
    Box(
        Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .height(liveRowHeight() * rows)
    ) {
        LazyColumn(state = state, modifier = Modifier.fillMaxSize().scrollEdgeFade(state)) {
            items(items, key = SongCompletionItem::key) { item ->
                SongCompletionActivityRow(
                    item,
                    parts = if (saving) item.selected else item.wanted,
                    modifier = Modifier.animateItem(
                        fadeInSpec = tween(260),
                        placementSpec = NeriMotion.smooth(IntOffset.VisibilityThreshold),
                        fadeOutSpec = tween(160)
                    )
                )
            }
        }
        if (items.isEmpty()) EmptyFilter()
    }
}

@Composable
internal fun SongCompletionFinishedContent(session: SongCompletionSession) {
    val context = LocalContext.current
    val failed = remember(session.items) { session.items.filter { it.phase == SongCompletionPhase.FAILED } }
    val covers = remember(session.items) { session.items.finishedCovers() }
    LaunchedEffect(session.id) { context.performHapticFeedback(HapticFeedbackEffect.Confirm) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (failed.isEmpty() && covers.isNotEmpty()) FinishedCovers(covers) else CurationFinishedBadge(hasFailures = failed.isNotEmpty())
        Text(
            text = pluralStringResource(AppR.plurals.song_completion_saved_count, session.savedCount, session.savedCount),
            style = MaterialTheme.typography.titleLarge
        )
        if (failed.isNotEmpty()) FailedSongs(failed)
    }
}

/** 最多五张，再多就叠得看不清了 */
internal fun List<SongCompletionItem>.finishedCovers(): List<String> = asSequence()
    .filter { it.phase == SongCompletionPhase.SAVED }
    .mapNotNull { item -> item.newCoverUrl?.takeIf { SongCompletionPart.COVER in item.selected } ?: item.song.shownCover() }
    .filter(String::isNotBlank)
    .distinct()
    .take(5)
    .toList()

@Composable
private fun ColumnScope.FailedSongs(failed: List<SongCompletionItem>) {
    Text(
        text = pluralStringResource(AppR.plurals.local_curation_failed_count, failed.size, failed.size),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error
    )
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .weight(1f, fill = false)
    ) {
        items(failed, key = SongCompletionItem::key) { SongCompletionActivityRow(it, parts = it.selected) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SongCompletionStats(session: SongCompletionSession) {
    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Outcome(stringResource(AppR.string.song_completion_stat_ready, session.count(SongCompletionPhase.READY)), colors.primary)
        Outcome(stringResource(AppR.string.song_completion_stat_complete, session.count(SongCompletionPhase.COMPLETE)), colors.tertiary)
        Outcome(stringResource(AppR.string.song_completion_stat_no_match, session.count(SongCompletionPhase.NO_MATCH)), colors.outline)
    }
}

/** 圆点的颜色对应进度条上的那一段 */
@Composable
private fun Outcome(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .size(8.dp)
                .background(color, CircleShape)
        )
        RollingText(text, MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 找到的那一刻，视频标题换成歌名，截图换成专辑封面；只换 [parts] 里有的，保存时显示的就是存进去的样子 */
@Composable
private fun SongCompletionActivityRow(item: SongCompletionItem, parts: Set<SongCompletionPart>, modifier: Modifier = Modifier) {
    val found = item.phase == SongCompletionPhase.READY || item.phase == SongCompletionPhase.SAVING || item.phase == SongCompletionPhase.SAVED
    val names = item.newNames?.takeIf { found && SongCompletionPart.NAMES in parts }
    val cover = item.newCoverUrl?.takeIf { found && SongCompletionPart.COVER in parts }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(liveRowHeight()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CompletionCover(item.song.shownCover(), cover, size = 44.dp)
        Column(modifier = Modifier.weight(1f)) {
            ActivityLine(names?.let { "${it.title} - ${it.artist}" } ?: item.song.displayName(), isTitle = true)
            ActivityLine(
                text = if (names != null && item.phase == SongCompletionPhase.READY) {
                    stringResource(AppR.string.song_completion_original_title, item.song.displayName())
                } else songCompletionStatus(item),
                isTitle = false,
                failed = item.phase == SongCompletionPhase.FAILED
            )
        }
        PhaseMark(item.phase)
    }
}

@Composable
private fun ActivityLine(text: String, isTitle: Boolean, failed: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    AnimatedContent(targetState = text, transitionSpec = { swapText() }, label = "activity-line") { shown ->
        Text(
            text = shown,
            style = if (isTitle) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
            color = if (failed) colors.error else if (isTitle) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** [drawIn] 为假时直接显示画好的样子，列表滚动时不会一行行重画 */
@Composable
internal fun PhaseMark(phase: SongCompletionPhase, drawIn: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    AnimatedContent(
        targetState = phase,
        modifier = Modifier.size(24.dp),
        transitionSpec = {
            (fadeIn(tween(160)) + scaleIn(NeriMotion.bouncy(), initialScale = 0.5f)).togetherWith(fadeOut(tween(90)))
        },
        contentAlignment = Alignment.Center,
        label = "phase-mark"
    ) { shown ->
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (shown) {
                SongCompletionPhase.SEARCHING, SongCompletionPhase.SAVING ->
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                SongCompletionPhase.LISTENING -> ListeningBars()
                SongCompletionPhase.QUEUED, SongCompletionPhase.WAITING -> PhaseIcon(Icons.Outlined.HourglassEmpty, colors.outline)
                SongCompletionPhase.READY, SongCompletionPhase.SAVED -> DrawnCheck(checked = true, drawIn = drawIn)
                SongCompletionPhase.COMPLETE ->
                    DrawnCheck(checked = true, drawIn = drawIn, color = colors.tertiary, onColor = colors.onTertiary)
                SongCompletionPhase.NO_MATCH -> PhaseIcon(Icons.Outlined.SearchOff, colors.outline)
                SongCompletionPhase.FAILED -> PhaseIcon(Icons.Outlined.ErrorOutline, colors.error)
            }
        }
    }
}

/** 正在听歌声时起伏的几根竖条 */
@Composable
private fun ListeningBars() {
    val color = MaterialTheme.colorScheme.primary
    val turn = rememberInfiniteTransition(label = "listening").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart),
        label = "listening-turn"
    )
    Canvas(Modifier.size(18.dp)) {
        val bar = 3.dp.toPx()
        val gap = (size.width - bar * LISTENING_BARS) / (LISTENING_BARS - 1)
        repeat(LISTENING_BARS) { index ->
            val wave = sin((turn.value + index * 0.29f) * 2f * PI.toFloat())
            val height = size.height * (0.6f + 0.35f * wave)
            drawRoundRect(color, Offset(index * (bar + gap), (size.height - height) / 2f), Size(bar, height), CornerRadius(bar / 2f))
        }
    }
}

@Composable
internal fun songCompletionStatus(item: SongCompletionItem): String = when (item.phase) {
    SongCompletionPhase.QUEUED -> stringResource(AppR.string.song_completion_phase_queued)
    SongCompletionPhase.SEARCHING -> stringResource(AppR.string.song_completion_phase_searching)
    SongCompletionPhase.WAITING -> stringResource(AppR.string.song_completion_phase_waiting)
    SongCompletionPhase.LISTENING -> stringResource(AppR.string.song_completion_phase_listening)
    SongCompletionPhase.READY -> item.track?.let { stringResource(AppR.string.song_completion_phase_ready, "${it.title} - ${it.artist}") }
        ?: stringResource(AppR.string.song_completion_phase_ready, stringResource(AppR.string.song_completion_part_lyrics))
    SongCompletionPhase.COMPLETE -> stringResource(AppR.string.song_completion_phase_complete)
    SongCompletionPhase.NO_MATCH -> stringResource(AppR.string.song_completion_phase_no_match)
    SongCompletionPhase.SAVING -> stringResource(AppR.string.song_completion_phase_saving)
    SongCompletionPhase.SAVED -> stringResource(AppR.string.song_completion_phase_saved)
    SongCompletionPhase.FAILED -> stringResource(AppR.string.song_completion_phase_failed)
}

/** 系统字号调大时行也要跟着高 */
@Composable
private fun liveRowHeight(): Dp = 60.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)

private const val LIVE_ROWS = 5
private const val LISTENING_BARS = 4
