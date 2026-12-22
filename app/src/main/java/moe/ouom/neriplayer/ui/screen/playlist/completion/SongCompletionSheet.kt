package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetFrame
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetHeader
import moe.ouom.neriplayer.R as AppR

/** 关掉面板不影响后台进度，再打开接着看；全部做完以后关掉才算结束这一次 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongCompletionSheet(
    songs: List<SongItem>,
    onDismissRequest: () -> Unit,
    coordinator: SongCompletionCoordinator = SongCompletionRuntime.coordinator
) {
    val session by coordinator.session.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    fun dismissAnimated() {
        scope.launch {
            runCatching { sheetState.hide() }
            if (coordinator.session.value?.stage == SongCompletionStage.FINISHED) coordinator.dismiss()
            onDismissRequest()
        }
    }

    CurationSheetFrame(sheetState, ::dismissAnimated) {
        CurationSheetHeader(
            title = stringResource(AppR.string.song_completion_title),
            subtitle = songCompletionSubtitle(session, songs.size),
            onClose = ::dismissAnimated
        )
        AnimatedContent(
            targetState = session?.stage,
            transitionSpec = {
                (fadeIn(tween(240, delayMillis = 80, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(320, easing = FastOutSlowInEasing)) { it / 10 })
                    .togetherWith(fadeOut(tween(120)))
                    .using(SizeTransform(clip = false))
            },
            label = "song-completion-stage"
        ) { stage ->
            if (stage == null) SongCompletionSetup(songs, coordinator)
            else session?.let { SongCompletionStageContent(stage, it, coordinator, ::dismissAnimated) }
        }
    }
}

@Composable
private fun SongCompletionSetup(songs: List<SongItem>, coordinator: SongCompletionCoordinator) {
    var options by remember { mutableStateOf(coordinator.lastOptions().fitting(songs)) }
    SongCompletionConfigureContent(
        songs = songs,
        options = options,
        onOptionsChange = { options = it },
        onStart = { coordinator.start(songs, options) }
    )
}

/** 歌单里没有 B 站歌曲时，只剩全部在线歌曲可选 */
internal fun SongCompletionOptions.fitting(songs: List<SongItem>): SongCompletionOptions =
    if (songs.none(SongItem::isVideoSong)) copy(scope = SongCompletionScope.ALL_ONLINE) else this

@Composable
private fun SongCompletionStageContent(
    stage: SongCompletionStage,
    session: SongCompletionSession,
    coordinator: SongCompletionCoordinator,
    onDone: () -> Unit
) {
    when (stage) {
        SongCompletionStage.ANALYZING, SongCompletionStage.SAVING -> SongCompletionProgressContent(
            session = session,
            saving = stage == SongCompletionStage.SAVING,
            onStop = coordinator::cancel
        )
        SongCompletionStage.REVIEW -> SongCompletionReviewContent(session, coordinator)
        SongCompletionStage.FINISHED -> SongCompletionFinishedContent(session, onRetry = { coordinator.retryFailed() }, onDone = onDone)
    }
}

@Composable
private fun songCompletionSubtitle(session: SongCompletionSession?, songCount: Int): String = when (session?.stage) {
    null -> pluralStringResource(AppR.plurals.song_completion_song_count, songCount, songCount)
    SongCompletionStage.ANALYZING -> stringResource(AppR.string.song_completion_analyzing, session.analyzedCount, session.total)
    SongCompletionStage.REVIEW -> pluralStringResource(AppR.plurals.song_completion_song_count, session.total, session.total)
    SongCompletionStage.SAVING -> stringResource(AppR.string.song_completion_saving, session.settledCount, session.selectedCount)
    SongCompletionStage.FINISHED ->
        stringResource(if (session.cancelled) AppR.string.song_completion_finished_stopped else AppR.string.song_completion_finished)
}
