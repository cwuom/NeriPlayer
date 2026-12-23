package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModAsk
import moe.ouom.neriplayer.mod.broker.ModDialogItem
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 模组用 `neri.ui.dialog` 弹出来的内容，在哪个页面都能显示 */
@Composable
internal fun ModAskHost(mods: AppMods = AppContainer.mods) {
    val ask by mods.screen.ask.collectAsStateWithLifecycle()
    ask?.let { ModAskDialog(it) }
    val consent by mods.screen.consent.collectAsStateWithLifecycle()
    consent?.let { ModConsentDialog(it) }
}

/** 样子由应用来画，并且始终写明来自哪个模组，模组没法装成应用自己的提示 */
@Composable
internal fun ModAskDialog(ask: ModAsk) = OriginalAppText {
    val dialog = ask.dialog
    val answers = remember(ask) { mutableStateMapOf<String, JsonPrimitive>().apply { putAll(dialog.defaults()) } }
    val choosing = dialog.items.isNotEmpty()
    MiuixSettingsDialog(
        onDismissRequest = { ask.reply(null) },
        title = { Text(dialog.title) },
        text = { ModAskBody(ask, answers) },
        confirmButton = {
            // 列表点一项就算回答，不需要再确认一次
            if (!choosing) MiuixSettingsButton(onClick = { ask.reply(modAskAnswer(answers)) }) {
                Text(dialog.confirm.ifBlank { stringResource(CoreCommonR.string.action_ok) })
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = { ask.reply(null) }) {
                Text(dialog.cancel.ifBlank { stringResource(CoreCommonR.string.action_cancel) })
            }
        }
    )
}

/** 只问一句话的弹窗，确认时交出 true；表单交出填好的内容 */
internal fun modAskAnswer(answers: Map<String, JsonPrimitive>): JsonElement =
    if (answers.isEmpty()) JsonPrimitive(true) else JsonObject(answers.toMap())

@Composable
private fun ModAskBody(ask: ModAsk, answers: SnapshotStateMap<String, JsonPrimitive>) = Column(Modifier.fillMaxWidth()) {
    Text(
        stringResource(CoreCommonR.string.mod_dialog_from, ask.modName), Modifier.padding(bottom = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
    )
    val dialog = ask.dialog
    if (ask.lines.isNotEmpty()) {
        Text(dialog.message, Modifier.padding(bottom = 8.dp))
        // 每条只占一行，名字再长也不会把别的挤出去
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
            items(ask.lines) { Text(it, Modifier.padding(vertical = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    } else if (dialog.items.isNotEmpty()) {
        if (dialog.message.isNotBlank()) Text(dialog.message, Modifier.padding(bottom = 8.dp).heightIn(max = 160.dp).verticalScroll(rememberScrollState()))
        LazyColumn(Modifier.fillMaxWidth().wider(12.dp).heightIn(max = 360.dp)) {
            items(dialog.items) { item -> ModAskItem(item) { ask.reply(item.answer) } }
        }
    } else Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
        if (dialog.message.isNotBlank()) Text(dialog.message, Modifier.padding(bottom = 8.dp))
        Column(Modifier.wider(16.dp)) { ModSettingRows(dialog.fields, answers, live = true) { key, value -> answers[key] = value } }
    }
}

/** 两边各放宽 [side]，抵掉每一行自己的留白，文字的左边缘就和标题对齐了 */
private fun Modifier.wider(side: Dp) = layout { measurable, constraints ->
    val extra = side.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = extra * 2))
    layout(placeable.width - extra * 2, placeable.height) { placeable.place(-extra, 0) }
}

@Composable
private fun ModAskItem(item: ModDialogItem, onClick: () -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 12.dp)
) {
    Text(item.title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
    if (item.detail.isNotBlank()) Text(
        item.detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium
    )
}
