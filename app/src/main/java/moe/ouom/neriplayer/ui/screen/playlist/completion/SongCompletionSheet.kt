package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetFrame
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetHeader
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.R as AppR

/** 关掉面板不影响后台进度，再打开接着看；全部做完以后关掉才算结束这一次 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongCompletionSheet(
    songs: List<SongItem>,
    onDismissRequest: () -> Unit,
    coordinator: SongCompletionCoordinator = SongCompletionRuntime.coordinator
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    fun dismissAnimated() {
        scope.launch {
            runCatching { sheetState.hide() }
            if (coordinator.session.value?.stage == SongCompletionStage.FINISHED) coordinator.dismiss()
            onDismissRequest()
        }
    }

    CurationSheetFrame(sheetState, ::dismissAnimated) { SongCompletionPanel(songs, coordinator, ::dismissAnimated) }
}

/** 标题、当前这一步和底部按钮；只有中间一块会换，上下两头一直在 */
@Composable
internal fun ColumnScope.SongCompletionPanel(songs: List<SongItem>, coordinator: SongCompletionCoordinator, onClose: () -> Unit) {
    val session by coordinator.session.collectAsStateWithLifecycle()
    // 退回选项页时会话已经清空，正在离开的那一步还要照着它画完
    val latest = remember { LatestSession() }
    session?.let { latest.value = it }
    var options by remember(session == null) { mutableStateOf(coordinator.lastOptions().fitting(songs)) }
    CurationSheetHeader(
        title = stringResource(AppR.string.song_completion_title),
        subtitle = songCompletionSubtitle(session, songs.size),
        onClose = onClose,
        badge = { SongCompletionBadge(session) }
    )
    AnimatedContent(
        targetState = session?.stage,
        modifier = Modifier.weight(1f, fill = false),
        transitionSpec = { completionStep() },
        label = "song-completion-stage"
    ) { stage ->
        if (stage == null) SongCompletionConfigureContent(songs, options) { options = it }
        else latest.value?.let { SongCompletionStageContent(stage, it, coordinator) }
    }
    SongCompletionActions(
        session = session,
        start = startAction(songs.inScope(options.scope), options) { coordinator.start(songs, options) },
        coordinator = coordinator,
        onDone = onClose
    )
}

private class LatestSession(var value: SongCompletionSession? = null)

/** 往后走时新的一步从右边来，退回去时从左边来；高度跟着弹性变化 */
private fun AnimatedContentTransitionScope<SongCompletionStage?>.completionStep(): ContentTransform {
    val direction = if ((targetState?.ordinal ?: -1) >= (initialState?.ordinal ?: -1)) 1 else -1
    return (fadeIn(tween(240, delayMillis = 70, easing = NeriMotion.EmphasizedDecelerate)) +
        slideInHorizontally(NeriMotion.smooth()) { direction * it / 9 })
        .togetherWith(fadeOut(tween(110)) + slideOutHorizontally(NeriMotion.smooth()) { -direction * it / 14 })
        .using(SizeTransform(clip = false) { _, _ -> NeriMotion.smooth() })
}

/** 歌单里没有 B 站歌曲时，只剩全部在线歌曲可选 */
internal fun SongCompletionOptions.fitting(songs: List<SongItem>): SongCompletionOptions =
    if (songs.none(SongItem::isVideoSong)) copy(scope = SongCompletionScope.ALL_ONLINE) else this

@Composable
private fun SongCompletionStageContent(stage: SongCompletionStage, session: SongCompletionSession, coordinator: SongCompletionCoordinator) {
    when (stage) {
        SongCompletionStage.ANALYZING, SongCompletionStage.SAVING ->
            SongCompletionProgressContent(session, saving = stage == SongCompletionStage.SAVING, coordinator)
        SongCompletionStage.REVIEW -> SongCompletionReviewContent(session, coordinator)
        SongCompletionStage.FINISHED -> SongCompletionFinishedContent(session)
    }
}

@Composable
private fun songCompletionSubtitle(session: SongCompletionSession?, songCount: Int): String = when (session?.stage) {
    null -> pluralStringResource(AppR.plurals.song_completion_song_count, songCount, songCount)
    SongCompletionStage.ANALYZING, SongCompletionStage.SAVING -> stringResource(AppR.string.song_completion_background)
    SongCompletionStage.REVIEW -> stringResource(AppR.string.song_completion_unchanged_yet)
    SongCompletionStage.FINISHED ->
        stringResource(if (session.cancelled) AppR.string.song_completion_finished_stopped else AppR.string.song_completion_finished)
}

/** 标题旁的图标跟着步骤换；处理时外面多一圈进度 */
@Composable
private fun SongCompletionBadge(session: SongCompletionSession?) {
    val colors = MaterialTheme.colorScheme
    val progress = animateFloatAsState(session?.progress ?: 0f, NeriMotion.smooth(), label = "badge-progress")
    val ring = animateFloatAsState(if (session?.busy == true) 1f else 0f, NeriMotion.smooth(), label = "badge-ring")
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val line = 3.dp.toPx()
            val area = Size(size.width - line, size.height - line)
            val corner = Offset(line / 2f, line / 2f)
            drawArc(colors.surfaceContainerHighest, 0f, 360f, false, corner, area, ring.value.coerceIn(0f, 1f), Stroke(line))
            drawArc(
                colors.primary, -90f, 360f * progress.value.coerceIn(0f, 1f), false, corner, area,
                ring.value.coerceIn(0f, 1f), Stroke(line, cap = StrokeCap.Round)
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val scale = 1f - 0.24f * ring.value
                    scaleX = scale
                    scaleY = scale
                }
                .background(colors.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = session.badgeIcon(),
                transitionSpec = {
                    (scaleIn(NeriMotion.bouncy(), initialScale = 0.4f) + fadeIn(tween(160))).togetherWith(scaleOut(targetScale = 0.6f) + fadeOut(tween(100)))
                },
                label = "badge-icon"
            ) { Icon(it, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(22.dp)) }
        }
    }
}

private fun SongCompletionSession?.badgeIcon(): ImageVector = when (this?.stage) {
    null -> Icons.Outlined.LibraryMusic
    SongCompletionStage.ANALYZING -> Icons.Outlined.Search
    SongCompletionStage.REVIEW -> Icons.Outlined.Checklist
    SongCompletionStage.SAVING -> Icons.Outlined.Save
    SongCompletionStage.FINISHED -> if (failedCount > 0) Icons.Outlined.ErrorOutline else Icons.Outlined.DoneAll
}
