package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import moe.ouom.neriplayer.ui.component.control.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import moe.ouom.neriplayer.ui.component.control.FilledTonalButton
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 单条详情：当前状态一目了然，下面直接改处理方式；保存才落盘，误触不会重置已跳过的次数。 */
@Composable
internal fun DislikeDetailSheet(
    item: DislikeListItem,
    nowMs: Long,
    onSave: (DislikePolicyTemplate) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val revision = item.entry.revision
    val original = remember(revision) { DislikePolicyDraft.from(item.entry, nowMs) }
    var draft by remember(revision) { mutableStateOf(original) }
    DislikeSheetScaffold(
        onDismiss = onDismiss,
        actions = {
            DetailActions(
                onRemove = onRemove,
                onSave = { onSave(draft.toTemplate()) },
                saveEnabled = draft != original || item.status == DislikeStatus.EXPIRED,
            )
        },
    ) {
        DetailHeader(item)
        Spacer(Modifier.height(18.dp))
        DislikeStatusHero(item, nowMs)
        Spacer(Modifier.height(22.dp))
        SectionLabel(stringResource(R.string.heartbeat_dislike_section_policy))
        DislikePolicyEditor(draft = draft, onDraftChange = { draft = it })
        if (item.entry.suppressCount != null && draft != original) {
            NoteText(stringResource(R.string.heartbeat_dislike_policy_reset_note))
        }
        MarkedAtText(item.entry)
    }
}

@Composable
private fun DetailActions(onRemove: () -> Unit, onSave: () -> Unit, saveEnabled: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilledTonalButton(
            onClick = onRemove,
            modifier = Modifier.weight(1f).height(52.dp),
            colors = if (NeriDesign.isClean) {
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    contentColor = MaterialTheme.colorScheme.error,
                )
            } else {
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            },
        ) { Text(stringResource(R.string.heartbeat_dislike_remove)) }
        Button(
            onClick = onSave,
            enabled = saveEnabled,
            modifier = Modifier.weight(1f).height(52.dp),
        ) { Text(stringResource(R.string.heartbeat_dislike_save)) }
    }
}

/** 新标记的默认处理。 */
@Composable
internal fun DislikeDefaultPolicySheet(
    template: DislikePolicyTemplate,
    onSave: (DislikePolicyTemplate) -> Unit,
    onDismiss: () -> Unit,
) {
    val original = remember(template) { DislikePolicyDraft.from(template) }
    var draft by remember(template) { mutableStateOf(original) }
    DislikeSheetScaffold(
        onDismiss = onDismiss,
        actions = {
            Button(
                onClick = { onSave(draft.toTemplate()) },
                enabled = draft != original,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.heartbeat_dislike_save)) }
        },
    ) {
        SheetTitle(
            title = stringResource(R.string.heartbeat_dislike_default_sheet_title),
            description = stringResource(R.string.heartbeat_dislike_default_sheet_desc),
        )
        DislikePolicyEditor(draft = draft, onDraftChange = { draft = it })
    }
}

/** 多选后统一改处理方式。 */
@Composable
internal fun DislikeBatchPolicySheet(
    count: Int,
    initial: DislikePolicyTemplate,
    onApply: (DislikePolicyTemplate) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(initial, stateSaver = DislikePolicyDraftSaver) {
        mutableStateOf(DislikePolicyDraft.from(initial))
    }
    DislikeSheetScaffold(
        onDismiss = onDismiss,
        actions = {
            Button(
                onClick = { onApply(draft.toTemplate()) },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(pluralStringResource(R.plurals.heartbeat_dislike_apply_to, count, count)) }
        },
    ) {
        SheetTitle(
            title = pluralStringResource(R.plurals.heartbeat_dislike_batch_sheet_title, count, count),
            description = stringResource(R.string.heartbeat_dislike_batch_sheet_desc),
        )
        DislikePolicyEditor(draft = draft, onDraftChange = { draft = it })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DislikeSheetScaffold(
    onDismiss: () -> Unit,
    actions: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val horizontalPadding = NeriDesign.tokens.pageHorizontalPadding
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 840.dp)) {
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = horizontalPadding)
                    .padding(top = 4.dp, bottom = 12.dp),
            ) { content() }
            // 按钮固定在面板底部：内容一长，保存按钮也不会被挤出屏幕
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding)
                    .padding(top = 8.dp, bottom = 24.dp),
            ) { actions() }
        }
    }
}

@Composable
private fun DetailHeader(item: DislikeListItem) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        DislikeArtwork(item, selectionMode = false, selected = false, size = 68.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.displayName(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = detailSubtitle(item),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun detailSubtitle(item: DislikeListItem): String {
    val kind = stringResource(
        if (item.entry.kind == DislikeKind.ARTIST) R.string.heartbeat_dislike_kind_artist_single
        else R.string.heartbeat_dislike_kind_song_single,
    )
    val subtitle = item.subtitle ?: return kind
    return subtitle + stringResource(R.string.heartbeat_dislike_separator) + kind
}

/** 状态大卡：标题说现在怎样，正文说什么时候会变，计次和限时各配一条进度。 */
@Composable
private fun DislikeStatusHero(item: DislikeListItem, nowMs: Long) {
    val status = item.status
    val colors = status.colors()
    val entry = item.entry
    // Clean 是淡色底 + 彩色字；Material 用整块容器色 + on 容器色，和 M3 的卡片一致
    val clean = NeriDesign.isClean
    val titleColor = if (clean) colors.accent else colors.onContainer
    val bodyColor = if (clean) MaterialTheme.colorScheme.onSurfaceVariant else colors.onContainer.copy(alpha = 0.8f)
    val glyphColors = if (clean) colors else colors.copy(container = colors.onContainer.copy(alpha = 0.12f))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (clean) 22.dp else 24.dp))
            .background(if (clean) colors.accent.copy(alpha = 0.11f) else colors.container)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusGlyph(status.icon(), glyphColors, size = 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(heroTitle(item, nowMs), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = titleColor)
                Text(heroBody(item, nowMs), style = MaterialTheme.typography.bodySmall, color = bodyColor)
            }
        }
        if (status == DislikeStatus.EXPIRED) return@Column
        countProgress(entry)?.let { HeroProgress(it, colors.accent) }
        dateProgress(entry, nowMs)?.let { progress ->
            HeroProgress(progress, DislikeStatus.DATE.tint())
            if (entry.suppressCount != null) NoteText(stringResource(R.string.heartbeat_dislike_hero_both_note))
        }
    }
}

@Composable
private fun HeroProgress(progress: Float, tint: Color) {
    LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .height(6.dp),
        color = tint,
        trackColor = tint.copy(alpha = 0.18f),
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

private fun countProgress(entry: DislikeEntry): Float? {
    val limit = entry.suppressCount?.takeIf { it > 0 } ?: return null
    return (entry.skippedCount.toFloat() / limit).coerceIn(0f, 1f)
}

@Composable
private fun heroTitle(item: DislikeListItem, nowMs: Long): String {
    val entry = item.entry
    return when (item.status) {
        DislikeStatus.PERMANENT -> stringResource(R.string.heartbeat_dislike_hero_permanent_title)
        DislikeStatus.EXPIRED -> stringResource(R.string.heartbeat_dislike_hero_expired_title)
        DislikeStatus.COUNT -> stringResource(
            R.string.heartbeat_dislike_hero_count_title,
            entry.skippedCount,
            entry.suppressCount ?: 0,
        )
        DislikeStatus.DATE -> {
            val days = remainingDays(entry.blockUntilMs ?: nowMs, nowMs)
            pluralStringResource(R.plurals.heartbeat_dislike_hero_date_title, days, days)
        }
    }
}

@Composable
private fun heroBody(item: DislikeListItem, nowMs: Long): String {
    val entry = item.entry
    return when (item.status) {
        DislikeStatus.PERMANENT -> stringResource(R.string.heartbeat_dislike_hero_permanent_body)
        DislikeStatus.EXPIRED -> {
            val days = daysUntilPurge(entry, nowMs) ?: 2
            pluralStringResource(R.plurals.heartbeat_dislike_hero_expired_body, days, days)
        }
        DislikeStatus.COUNT -> {
            val left = (entry.suppressCount ?: 0) - entry.skippedCount
            if (left <= 0) {
                stringResource(R.string.heartbeat_dislike_hero_count_done)
            } else {
                pluralStringResource(R.plurals.heartbeat_dislike_hero_count_body, left, left)
            }
        }
        DislikeStatus.DATE -> stringResource(
            R.string.heartbeat_dislike_hero_date_body,
            formatDate(entry.blockUntilMs ?: nowMs),
        )
    }
}

@Composable
private fun MarkedAtText(entry: DislikeEntry) {
    val text = if (entry.hasKnownMarkTime()) {
        stringResource(R.string.heartbeat_dislike_marked_at, formatDate(entry.createdAtMs))
    } else {
        stringResource(R.string.heartbeat_dislike_marked_early)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, start = 4.dp),
    )
}

@Composable
private fun SheetTitle(title: String, description: String) {
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(18.dp))
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
    )
}

@Composable
private fun NoteText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp, start = 4.dp),
    )
}

private fun formatDate(epochMs: Long): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(epochMs))

private val DislikePolicyDraftSaver = listSaver<DislikePolicyDraft, Any>(
    save = { listOf(it.permanent, it.countEnabled, it.count, it.daysEnabled, it.days) },
    restore = {
        DislikePolicyDraft(
            permanent = it[0] as Boolean,
            countEnabled = it[1] as Boolean,
            count = it[2] as Int,
            daysEnabled = it[3] as Boolean,
            days = it[4] as Int,
        )
    },
)
