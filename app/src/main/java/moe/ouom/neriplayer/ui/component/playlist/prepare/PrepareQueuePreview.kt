package moe.ouom.neriplayer.ui.component.playlist.prepare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.prepare.PrepareHold
import moe.ouom.neriplayer.core.player.prepare.PrepareProgress
import moe.ouom.neriplayer.core.player.prepare.SongPreparation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationProgressCard
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationStatPill

/** 在设置里看预处理做到哪了，也能在这里停下或清掉 */
@Composable
internal fun PrepareQueuePreview() {
    val controller = remember { SongPreparation.controllerOrNull() } ?: return
    val progress by controller.progress.collectAsStateWithLifecycle()
    val automatic by SongPreparation.automatic.collectAsStateWithLifecycle()
    PrepareQueueStatus(progress, automatic, remember(controller) { controller.actions(emptyList()) {} })
}

@Composable
internal fun PrepareQueueStatus(progress: PrepareProgress, automatic: SongItem?, actions: SongPrepareActions) {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        if (progress.active) {
            PrepareProgressCard(progress, actions, showsUpcoming = true)
        } else {
            Text(
                automatic?.let { stringResource(CoreCommonR.string.song_prepare_automatic, it.name) } ?: stringResource(CoreCommonR.string.song_prepare_idle),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun PrepareProgressCard(progress: PrepareProgress, actions: SongPrepareActions, showsUpcoming: Boolean = false) {
    CurationProgressCard(
        label = stringResource(CoreCommonR.string.song_prepare_progress, progress.finished, progress.total),
        progress = progress.finished.toFloat() / progress.total.coerceAtLeast(1)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            progress.describe()?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (showsUpcoming && progress.upcoming.isNotEmpty()) {
                Text(
                    stringResource(CoreCommonR.string.song_prepare_upcoming, progress.upcoming.joinToString(" · ") { it.name }),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (progress.waitingForNetwork > 0) {
                    CurationStatPill(
                        stringResource(CoreCommonR.string.song_prepare_waiting_wifi, progress.waitingForNetwork),
                        MaterialTheme.colorScheme.tertiary
                    )
                }
                if (progress.waitingForModel > 0) {
                    CurationStatPill(stringResource(CoreCommonR.string.spatial_model_failed), MaterialTheme.colorScheme.tertiary)
                }
                if (progress.failed > 0) {
                    CurationStatPill(stringResource(CoreCommonR.string.song_prepare_failed, progress.failed), MaterialTheme.colorScheme.error)
                }
            }
            FlowRow {
                HapticTextButton(onClick = if (progress.working) actions.onPause else actions.onResume) {
                    Text(stringResource(if (progress.working) CoreCommonR.string.player_pause else CoreCommonR.string.song_prepare_resume))
                }
                HapticTextButton(onClick = actions.onClear) { Text(stringResource(CoreCommonR.string.song_prepare_clear)) }
            }
        }
    }
}

@Composable
private fun PrepareProgress.describe(): String? = when (hold) {
    PrepareHold.POWER_SAVER -> stringResource(CoreCommonR.string.song_prepare_hold_power_saver)
    PrepareHold.HOT -> stringResource(CoreCommonR.string.song_prepare_hold_hot)
    null -> song?.name
}
