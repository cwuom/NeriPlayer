package moe.ouom.neriplayer.ui.screen.playlist.curation

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.TaskAlt
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.stringResId
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsInlineMessage
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun LocalCurationProgressContent(
    session: LocalCurationSession,
    onStop: () -> Unit
) {
    val applying = session.stage == LocalCurationStage.APPLYING
    val done = if (applying) session.applyingDoneCount else session.analyzedCount
    val total = if (applying) session.applyTotal else session.total
    val visibleItems = if (applying) {
        session.items.filter {
            it.hasSelection || it.phase == LocalCurationItemPhase.APPLIED ||
                it.phase == LocalCurationItemPhase.FAILED
        }
    } else {
        session.items
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        CurationProgressCard(
            label = stringResource(
                if (applying) AppR.string.local_curation_applying_progress else AppR.string.local_curation_analyzing_progress,
                done,
                total
            ),
            progress = if (total > 0) done.toFloat() / total else 0f
        ) {
            if (!applying) LocalCurationStatsRow(session)
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(visibleItems, key = LocalCurationItem::key) { item ->
                LocalCurationActivityRow(item = item, modifier = Modifier.animateItem())
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MiuixSettingsOutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(
                        if (applying) {
                            AppR.string.local_curation_stop_applying
                        } else {
                            AppR.string.local_curation_stop_analyzing
                        }
                    )
                )
            }
            if (applying) {
                Text(
                    text = stringResource(AppR.string.local_curation_stop_applying_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }
        }
    }
}

@Composable
internal fun LocalCurationFinishedContent(
    session: LocalCurationSession,
    onRetry: () -> Unit,
    onDone: () -> Unit
) {
    val hasFailures = session.failedCount > 0
    val failedItems = session.items.filter { it.phase == LocalCurationItemPhase.FAILED }
    var writeAccessDenied by remember { mutableStateOf(false) }
    val requestWriteAccess = rememberLocalCurationWriteAccessRequester(
        songs = { failedItems.map { it.song } },
        onGranted = onRetry,
        onDenied = { writeAccessDenied = true }
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CurationFinishedBadge(hasFailures)
        Text(
            text = pluralStringResource(
                AppR.plurals.local_curation_written_count,
                session.appliedCount,
                session.appliedCount
            ),
            style = MaterialTheme.typography.titleLarge
        )
        if (hasFailures) {
            Text(
                text = pluralStringResource(
                    AppR.plurals.local_curation_failed_count,
                    session.failedCount,
                    session.failedCount
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .weight(1f, fill = false)
            ) {
                items(failedItems, key = LocalCurationItem::key) { item ->
                    LocalCurationActivityRow(item = item)
                }
            }
            if (writeAccessDenied) {
                MiuixSettingsInlineMessage(
                    message = stringResource(AppR.string.local_curation_write_access_denied),
                    isSuccess = false,
                    onClose = { writeAccessDenied = false }
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (hasFailures) {
                MiuixSettingsOutlinedButton(
                    onClick = requestWriteAccess,
                    modifier = Modifier.weight(1f)
                ) {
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
internal fun LocalCurationStatsRow(session: LocalCurationSession) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CurationStatPill(
            text = stringResource(AppR.string.local_curation_stat_ready, session.count(LocalCurationItemPhase.READY)),
            dotColor = MaterialTheme.colorScheme.primary
        )
        CurationStatPill(
            text = stringResource(
                AppR.string.local_curation_stat_complete,
                session.count(LocalCurationItemPhase.COMPLETE)
            ),
            dotColor = MaterialTheme.colorScheme.tertiary
        )
        CurationStatPill(
            text = stringResource(
                AppR.string.local_curation_stat_no_match,
                session.count(LocalCurationItemPhase.NO_MATCH)
            ),
            dotColor = MaterialTheme.colorScheme.outline
        )
        val unsupported = session.count(LocalCurationItemPhase.UNSUPPORTED)
        if (unsupported > 0) {
            CurationStatPill(
                text = stringResource(AppR.string.local_curation_stat_unsupported, unsupported),
                dotColor = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
internal fun LocalCurationActivityRow(item: LocalCurationItem, modifier: Modifier = Modifier) {
    CurationActivityRow(
        title = item.song.displayName(),
        status = localCurationItemStatus(item),
        failed = item.phase == LocalCurationItemPhase.FAILED,
        phase = item.phase,
        icon = { LocalCurationPhaseIcon(it) },
        modifier = modifier
    )
}

@Composable
private fun LocalCurationPhaseIcon(phase: LocalCurationItemPhase) {
    val colors = MaterialTheme.colorScheme
    when (phase) {
        LocalCurationItemPhase.ANALYZING,
        LocalCurationItemPhase.APPLYING -> CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp
        )
        LocalCurationItemPhase.QUEUED -> PhaseIcon(Icons.Outlined.HourglassEmpty, colors.outline)
        LocalCurationItemPhase.READY -> PhaseIcon(Icons.Outlined.TaskAlt, colors.primary)
        LocalCurationItemPhase.COMPLETE -> PhaseIcon(Icons.Outlined.CheckCircle, colors.tertiary)
        LocalCurationItemPhase.NO_MATCH -> PhaseIcon(Icons.Outlined.SearchOff, colors.outline)
        LocalCurationItemPhase.UNSUPPORTED -> PhaseIcon(Icons.Outlined.Block, colors.error)
        LocalCurationItemPhase.APPLIED -> PhaseIcon(Icons.Filled.CheckCircle, colors.primary)
        LocalCurationItemPhase.FAILED -> PhaseIcon(Icons.Outlined.ErrorOutline, colors.error)
    }
}

@Composable
internal fun localCurationItemStatus(item: LocalCurationItem): String = when (item.phase) {
    LocalCurationItemPhase.QUEUED -> stringResource(AppR.string.local_curation_phase_queued)
    LocalCurationItemPhase.ANALYZING,
    LocalCurationItemPhase.APPLYING -> item.song.displayArtist()
    LocalCurationItemPhase.READY -> localCurationProposalSummary(item)
    LocalCurationItemPhase.COMPLETE -> stringResource(AppR.string.local_curation_phase_complete)
    LocalCurationItemPhase.NO_MATCH -> stringResource(AppR.string.local_curation_phase_no_match)
    LocalCurationItemPhase.UNSUPPORTED -> stringResource(AppR.string.local_curation_phase_unsupported)
    LocalCurationItemPhase.APPLIED -> stringResource(AppR.string.local_curation_phase_applied)
    LocalCurationItemPhase.FAILED -> stringResource(
        when (item.failure) {
            LocalCurationFailure.COVER_PREPARE -> AppR.string.local_curation_failure_cover_prepare
            LocalCurationFailure.COVER_WRITE -> AppR.string.local_curation_failure_cover_write
            LocalCurationFailure.FILE_WRITE -> AppR.string.local_curation_failure_file_write
            LocalCurationFailure.LYRICS_WRITE, null -> AppR.string.local_curation_failure_lyrics
        }
    )
}

@Composable
private fun localCurationProposalSummary(item: LocalCurationItem): String {
    val parts = buildList {
        item.lyric?.let { lyric ->
            add(
                stringResource(AppR.string.local_curation_section_lyrics) + " · " +
                    lyricOriginLabel(lyric)
            )
        }
        item.cover?.let { cover ->
            add(
                stringResource(AppR.string.local_curation_section_cover) + " · " +
                    coverOriginLabel(cover)
            )
        }
    }
    return parts.joinToString("  ")
}

@Composable
internal fun lyricOriginLabel(lyric: LocalCurationLyricProposal): String {
    val source = lyric.source
    return if (lyric.origin == LocalCurationLyricOrigin.EXISTING || source == null) {
        stringResource(AppR.string.local_curation_lyric_existing)
    } else {
        stringResource(source.stringResId())
    }
}

@Composable
internal fun coverOriginLabel(cover: LocalCurationCoverProposal): String = stringResource(
    when (cover.origin) {
        LocalCurationCoverOrigin.FOLDER -> AppR.string.local_curation_cover_folder
        LocalCurationCoverOrigin.ONLINE -> AppR.string.local_curation_cover_online
    }
)
