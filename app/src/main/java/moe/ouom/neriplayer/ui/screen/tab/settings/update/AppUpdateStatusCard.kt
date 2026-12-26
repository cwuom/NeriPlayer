package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateCandidate
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.candidate
import moe.ouom.neriplayer.core.update.offeredVersion
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsOutlinedButton
import moe.ouom.neriplayer.ui.theme.ContinuousRoundedCornerShape
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring

internal class AppUpdateStatusActions(
    val onCheck: () -> Unit,
    val onUpdate: () -> Unit,
    val onCancel: () -> Unit,
    val onRetry: () -> Unit,
    val onOpenReleasePage: (String) -> Unit,
    val onUseProxy: () -> Unit = {}
)

@Composable
internal fun AppUpdateStatusCard(
    state: AppUpdateState,
    channel: AppUpdateChannel,
    deltaEnabled: Boolean,
    actions: AppUpdateStatusActions,
    offersProxy: Boolean = false
) {
    val presentation = appUpdateStatusPresentation(state)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AppUpdateStatusBadge(presentation)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                AnimatedContent(
                    targetState = presentation.titleRes,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "app_update_status_title"
                ) { titleRes ->
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                statusSubtitleLines(state, channel).forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        presentation.detailRes?.let { detail ->
            Text(
                text = stringResource(detail),
                style = MaterialTheme.typography.bodyMedium,
                color = if (presentation.tone == AppUpdateTone.Error) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        val candidate = state.candidate
        if (candidate != null) {
            AppUpdateCandidateSummary(candidate, deltaEnabled)
        }
        AnimatedVisibility(
            visible = state is AppUpdateState.Downloading,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            (state as? AppUpdateState.Downloading)?.let { AppUpdateProgressBar(it.progress) }
        }
        AppUpdateStatusButtons(state, actions, offersProxy)
        if (candidate != null && candidate.notes.isNotBlank()) {
            AppUpdateReleaseNotes(candidate.notes, showsLinks = !candidate.notesRelayed)
        }
    }
}

/** 当前与最新版本各占一行、完整显示，通道与检查时间放在最后一行 */
@Composable
private fun statusSubtitleLines(state: AppUpdateState, channel: AppUpdateChannel): List<String> {
    val context = LocalContext.current
    val current = stringResource(R.string.app_update_current_version, BuildConfig.VERSION_NAME)
    val latestVersion = when (state) {
        is AppUpdateState.UpToDate -> state.latestVersion
        is AppUpdateState.NoCompatibleBuild -> state.latestVersion
        else -> state.offeredVersion
    }
    val latest = latestVersion?.let { stringResource(R.string.app_update_latest_version, it) }
    // 用具体时间而不是“几分钟前”，页面长时间停留也不会显示过时的相对时间
    val checked = (state as? AppUpdateState.UpToDate)?.let {
        stringResource(
            R.string.app_update_checked_at,
            DateUtils.formatDateTime(context, it.checkedAt, DateUtils.FORMAT_SHOW_TIME)
        )
    }
    return listOfNotNull(
        current,
        latest,
        listOfNotNull(stringResource(channel.labelRes()), checked).joinToString(" · ")
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppUpdateCandidateSummary(candidate: AppUpdateCandidate, deltaEnabled: Boolean) {
    val context = LocalContext.current
    val full = formatUpdateSize(context, candidate.apk.size)
    val delta = candidate.delta?.takeIf { deltaEnabled }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppUpdateChip(candidate.version, emphasized = true)
        AppUpdateChip(
            if (delta != null) {
                stringResource(R.string.app_update_size_delta, formatUpdateSize(context, delta.size), full)
            } else {
                stringResource(R.string.app_update_size_full, full)
            }
        )
    }
}

@Composable
internal fun AppUpdateChip(text: String, emphasized: Boolean = false) {
    val container = if (emphasized) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(NeriDesign.tokens.chipShape)
            .background(container)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
internal fun AppUpdateProgressBar(progress: AppUpdateProgress) {
    val context = LocalContext.current
    val fraction by animateFloatAsState(progress.fraction.coerceIn(0f, 1f), spring(), label = "app_update_progress")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape),
            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        )
        val text = if (progress.stage == AppUpdateProgress.Stage.Patch) {
            "${(fraction * 100).toInt()}%"
        } else {
            stringResource(
                R.string.app_update_progress_bytes,
                formatUpdateSize(context, progress.completedBytes),
                formatUpdateSize(context, progress.totalBytes)
            )
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppUpdateStatusButtons(state: AppUpdateState, actions: AppUpdateStatusActions, offersProxy: Boolean) {
    val pageUrl = state.candidate?.pageUrl
    // 失败时最多四个按钮，窄屏下自动换行
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (state) {
            is AppUpdateState.Available -> MiuixSettingsButton(onClick = actions.onUpdate) {
                Text(stringResource(R.string.app_update_action_update))
            }
            is AppUpdateState.AvailableExternally -> MiuixSettingsButton(
                onClick = { actions.onOpenReleasePage(state.build.pageUrl) }
            ) {
                Text(stringResource(R.string.app_update_action_download_github))
            }
            is AppUpdateState.Downloading -> MiuixSettingsOutlinedButton(onClick = actions.onCancel) {
                Text(stringResource(R.string.app_update_action_cancel))
            }
            is AppUpdateState.Failed -> MiuixSettingsButton(
                onClick = if (state.candidate != null) actions.onRetry else actions.onCheck
            ) {
                Text(stringResource(R.string.app_update_action_retry))
            }
            AppUpdateState.Checking, is AppUpdateState.Installing -> MiuixSettingsButton(onClick = {}, enabled = false) {
                Text(stringResource(R.string.app_update_action_check))
            }
            else -> MiuixSettingsButton(onClick = actions.onCheck) {
                Text(stringResource(R.string.app_update_action_check))
            }
        }
        if (offersProxy) {
            MiuixSettingsOutlinedButton(onClick = actions.onUseProxy) {
                Text(stringResource(R.string.app_update_action_use_proxy))
            }
        }
        if (state is AppUpdateState.Failed && state.candidate != null) {
            // 候选版本可能已被新构建替换，失败后允许重新拉取发布信息
            MiuixSettingsOutlinedButton(onClick = actions.onCheck) {
                Text(stringResource(R.string.app_update_action_check))
            }
        }
        if (pageUrl != null) {
            MiuixSettingsOutlinedButton(onClick = { actions.onOpenReleasePage(pageUrl) }) {
                Text(stringResource(R.string.app_update_action_release_page))
            }
        }
    }
}

@Composable
private fun AppUpdateStatusBadge(presentation: AppUpdateStatusPresentation) {
    val accent by animateColorAsState(toneColor(presentation.tone), label = "app_update_badge")
    val clean = NeriDesign.isClean
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(if (clean) ContinuousRoundedCornerShape(14.dp) else CircleShape)
            .background(if (clean) accent else accent.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = presentation.icon,
            contentDescription = null,
            tint = if (clean) Color.White else accent,
            modifier = Modifier.size(26.dp)
        )
    }
}

@Composable
private fun toneColor(tone: AppUpdateTone): Color {
    val scheme = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    return when (tone) {
        AppUpdateTone.Neutral -> if (clean) Color(0xFF8E8E93) else scheme.onSurfaceVariant
        AppUpdateTone.Positive -> if (clean) Color(0xFF30D158) else scheme.tertiary
        AppUpdateTone.Accent -> if (clean) Color(0xFF0A84FF) else scheme.primary
        AppUpdateTone.Warning -> if (clean) Color(0xFFFF9F0A) else scheme.secondary
        AppUpdateTone.Error -> if (clean) Color(0xFFFF453A) else scheme.error
    }
}
