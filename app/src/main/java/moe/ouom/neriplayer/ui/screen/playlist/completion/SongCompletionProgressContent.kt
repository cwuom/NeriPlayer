package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationActivityRow
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationFinishedBadge
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationProgressCard
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationStatPill
import moe.ouom.neriplayer.ui.screen.playlist.curation.PhaseIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR

@Composable
internal fun SongCompletionProgressContent(session: SongCompletionSession, saving: Boolean, onStop: () -> Unit) {
    val done = if (saving) session.settledCount else session.analyzedCount
    val total = if (saving) session.selectedCount else session.total
    val shown = if (saving) session.items.filter { it.hasSelection } else session.items
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        CurationProgressCard(
            label = stringResource(if (saving) AppR.string.song_completion_saving else AppR.string.song_completion_analyzing, done, total),
            progress = if (total > 0) done.toFloat() / total else 0f
        ) {
            if (!saving) SongCompletionStats(session)
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(shown, key = SongCompletionItem::key) { SongCompletionActivityRow(it, Modifier.animateItem()) }
        }
        MiuixSettingsOutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (saving) AppR.string.song_completion_stop_saving else AppR.string.song_completion_stop_analyzing))
        }
    }
}

@Composable
internal fun SongCompletionFinishedContent(session: SongCompletionSession, onRetry: () -> Unit, onDone: () -> Unit) {
    val failed = session.items.filter { it.phase == SongCompletionPhase.FAILED }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CurationFinishedBadge(hasFailures = failed.isNotEmpty())
        Text(
            text = pluralStringResource(AppR.plurals.song_completion_saved_count, session.savedCount, session.savedCount),
            style = MaterialTheme.typography.titleLarge
        )
        if (failed.isNotEmpty()) {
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
                items(failed, key = SongCompletionItem::key) { SongCompletionActivityRow(it) }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (failed.isNotEmpty()) {
                MiuixSettingsOutlinedButton(onClick = onRetry, modifier = Modifier.weight(1f)) {
                    Text(stringResource(AppR.string.local_curation_retry_failed))
                }
            }
            MiuixSettingsButton(onClick = onDone, modifier = Modifier.weight(1f)) {
                Text(stringResource(CoreCommonR.string.action_done))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SongCompletionStats(session: SongCompletionSession) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CurationStatPill(stringResource(AppR.string.song_completion_stat_ready, session.count(SongCompletionPhase.READY)), colors.primary)
        CurationStatPill(
            stringResource(AppR.string.song_completion_stat_complete, session.count(SongCompletionPhase.COMPLETE)), colors.tertiary
        )
        CurationStatPill(
            stringResource(AppR.string.song_completion_stat_no_match, session.count(SongCompletionPhase.NO_MATCH)), colors.outline
        )
    }
}

@Composable
private fun SongCompletionActivityRow(item: SongCompletionItem, modifier: Modifier = Modifier) {
    CurationActivityRow(
        title = item.song.displayName(),
        status = songCompletionStatus(item),
        failed = item.phase == SongCompletionPhase.FAILED,
        phase = item.phase,
        icon = { SongCompletionPhaseIcon(it) },
        modifier = modifier
    )
}

@Composable
private fun SongCompletionPhaseIcon(phase: SongCompletionPhase) {
    val colors = MaterialTheme.colorScheme
    when (phase) {
        SongCompletionPhase.SEARCHING, SongCompletionPhase.LISTENING, SongCompletionPhase.SAVING ->
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        SongCompletionPhase.QUEUED -> PhaseIcon(Icons.Outlined.HourglassEmpty, colors.outline)
        SongCompletionPhase.READY -> PhaseIcon(Icons.Outlined.TaskAlt, colors.primary)
        SongCompletionPhase.COMPLETE -> PhaseIcon(Icons.Outlined.CheckCircle, colors.tertiary)
        SongCompletionPhase.NO_MATCH -> PhaseIcon(Icons.Outlined.SearchOff, colors.outline)
        SongCompletionPhase.SAVED -> PhaseIcon(Icons.Filled.CheckCircle, colors.primary)
        SongCompletionPhase.FAILED -> PhaseIcon(Icons.Outlined.ErrorOutline, colors.error)
    }
}

@Composable
internal fun songCompletionStatus(item: SongCompletionItem): String = when (item.phase) {
    SongCompletionPhase.QUEUED -> stringResource(AppR.string.song_completion_phase_queued)
    SongCompletionPhase.SEARCHING -> stringResource(AppR.string.song_completion_phase_searching)
    SongCompletionPhase.LISTENING -> stringResource(AppR.string.song_completion_phase_listening)
    SongCompletionPhase.READY -> item.track?.let { stringResource(AppR.string.song_completion_phase_ready, "${it.title} - ${it.artist}") }
        ?: stringResource(AppR.string.song_completion_phase_ready, stringResource(AppR.string.song_completion_part_lyrics))
    SongCompletionPhase.COMPLETE -> stringResource(AppR.string.song_completion_phase_complete)
    SongCompletionPhase.NO_MATCH -> stringResource(AppR.string.song_completion_phase_no_match)
    SongCompletionPhase.SAVING -> stringResource(AppR.string.song_completion_phase_saving)
    SongCompletionPhase.SAVED -> stringResource(AppR.string.song_completion_phase_saved)
    SongCompletionPhase.FAILED -> stringResource(AppR.string.song_completion_phase_failed)
}
