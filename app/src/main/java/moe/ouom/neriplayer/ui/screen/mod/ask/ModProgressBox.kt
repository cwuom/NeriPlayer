package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModWorking
import moe.ouom.neriplayer.mod.dialog.ModProgressStep
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.overlay.useCompactAlertLayout
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

private const val MESSAGE_LINES = 2

/** 点到外面不算取消，免得做到一半被误停。返回手势和取消按钮一样 */
@Composable
internal fun ModProgressBox(work: ModWorking) {
    val progress = work.progress
    val compact = useCompactAlertLayout()
    val icon = progress.icon
    val centered = icon != null && !compact
    MiuixSettingsDialog(
        onDismissRequest = work::cancel,
        icon = if (icon == null) null else { { ModAskIcon(icon, progress.owner, size = if (compact) 36.dp else 52.dp) } },
        title = { Text(progress.title, Modifier.semantics { heading() }, textAlign = if (centered) TextAlign.Center else TextAlign.Start) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                ModAskByline(work.modName, progress.owner, icon, Modifier.padding(bottom = 16.dp), centered)
                val step by progress.step.collectAsStateWithLifecycle()
                ModProgressStatus(step)
            }
        },
        confirmButton = {},
        dismissButton = {
            MiuixSettingsTextButton(work::cancel) { Text(progress.cancel.ifBlank { stringResource(CoreCommonR.string.action_cancel) }) }
        },
        properties = DialogProperties(
            dismissOnClickOutside = false, decorFitsSystemWindows = !NeriDesign.isClean, usePlatformDefaultWidth = !compact
        )
    )
}

@Composable
private fun ModProgressStatus(step: ModProgressStep) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val value = step.value
    if (step.message.isNotEmpty() || value != null) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.Bottom) {
        // 出现过两行以后一直留着两行，弹窗不会随着歌名长短一高一矮
        var lines by remember { mutableIntStateOf(1) }
        Text(
            step.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, minLines = lines, maxLines = MESSAGE_LINES,
            overflow = TextOverflow.Ellipsis, onTextLayout = { lines = maxOf(lines, it.lineCount) }
        )
        if (value != null) Text(
            stringResource(CoreCommonR.string.mod_progress_percent, (value * 100).toInt()),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurface
        )
    }
    if (value == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        val shown by animateFloatAsState(value, NeriMotion.smooth(), label = "mod progress")
        LinearProgressIndicator({ shown.coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
    }
}
