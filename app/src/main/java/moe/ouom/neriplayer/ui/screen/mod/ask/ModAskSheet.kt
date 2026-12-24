package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.dialog.ModDialogButton
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.DialogButtonHeight
import moe.ouom.neriplayer.ui.component.overlay.FilledDialogActionButton
import moe.ouom.neriplayer.ui.component.overlay.SheetActionBar
import moe.ouom.neriplayer.ui.component.overlay.SheetSecondaryButton
import moe.ouom.neriplayer.ui.component.overlay.SheetTitleInset
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback

/** 从底部升起的样子。标题和按钮固定，中间滚动；先收回去再回答，不会突然消失 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModAskSheet(state: ModAskState) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    val surface = MaterialTheme.colorScheme.surface
    val close: (JsonElement?) -> Unit = { answer -> scope.launch { sheet.hide() }.invokeOnCompletion { state.ask.reply(answer) } }
    state.page?.let { ModAskPageEffects(it, close) }
    DensityScaledModalBottomSheet({ state.ask.reply(null) }, sheetState = sheet, containerColor = surface) {
        Column(Modifier.heightIn(max = rememberSheetContentMaxHeight()).bottomSheetScrollGuard()) {
            ModSheetTitle(state)
            ModAskContent(
                state, ModAskCards.Sheet, scroll,
                Modifier.weight(1f, fill = false).sheetEdgeFade(
                    surface, { if (scroll.canScrollBackward) Int.MAX_VALUE else 0 }, { if (scroll.canScrollForward) Int.MAX_VALUE else 0 }
                ),
                picture = state.dialog.image?.takeIf { it.wide }
            ) { close(it.answer) }
            ModSheetButtons(state, close)
        }
    }
}

/** 方形的图放在标题左边，像一首歌的封面 */
@Composable
private fun ModSheetTitle(state: ModAskState) = Row(
    Modifier.fillMaxWidth().padding(horizontal = SheetTitleInset).padding(bottom = 16.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically
) {
    val dialog = state.dialog
    val square = dialog.image?.takeIf { !it.wide }
    when {
        square != null -> ModAskPicture(square, Modifier.size(64.dp), corner = 14.dp)
        dialog.image == null -> dialog.icon?.let { ModAskIcon(it, dialog.owner, dialog.buttons.firstOrNull()?.danger == true, size = 48.dp) }
    }
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Text(
            dialog.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis
        )
        ModAskByline(state.ask.modName, dialog.owner, dialog.icon.takeIf { dialog.image == null })
    }
}

/** 主按钮在右边。有三个时它单独占一整行，和弹窗的排法一样 */
@Composable
private fun ModSheetButtons(state: ModAskState, close: (JsonElement?) -> Unit) = SheetActionBar {
    val dialog = state.dialog
    val tall = Modifier.heightIn(min = DialogButtonHeight)
    val cancel: @Composable (Modifier) -> Unit = { modifier ->
        ModSheetButton(null, modifier, { close(null) }) { Text(dialog.cancel.ifBlank { stringResource(CoreCommonR.string.action_cancel) }) }
    }
    val second = dialog.buttons.getOrNull(1)
    when {
        !state.needsButton -> cancel(tall.fillMaxWidth())
        second == null -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            cancel(tall.weight(1f))
            ModAskMainButton(state, tall.weight(1f), close)
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ModAskMainButton(state, tall.fillMaxWidth(), close)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                cancel(tall.weight(1f))
                ModSheetButton(second, tall.weight(1f), { close(state.answer(second)) }, state.complete) { Text(second.title) }
            }
        }
    }
}

@Composable
private fun ModSheetButton(
    button: ModDialogButton?, modifier: Modifier, onClick: () -> Unit, enabled: Boolean = true, text: @Composable () -> Unit
) {
    val context = LocalContext.current
    SheetSecondaryButton({
        context.performHapticFeedback()
        onClick()
    }, modifier, enabled) {
        val color = if (button?.danger == true && enabled) MaterialTheme.colorScheme.error else LocalContentColor.current
        CompositionLocalProvider(LocalContentColor provides color, content = text)
    }
}

/** 确认按钮或者模组写的第一个按钮，还没选够时点不了 */
@Composable
internal fun ModAskMainButton(state: ModAskState, modifier: Modifier = Modifier, onAnswer: (JsonElement?) -> Unit) {
    val context = LocalContext.current
    val button = state.dialog.buttons.firstOrNull()
    FilledDialogActionButton({
        context.performHapticFeedback()
        onAnswer(state.answer(button))
    }, modifier, state.complete, destructive = button?.danger == true) {
        Text(button?.title ?: state.dialog.confirm.ifBlank { stringResource(CoreCommonR.string.action_ok) })
    }
}
