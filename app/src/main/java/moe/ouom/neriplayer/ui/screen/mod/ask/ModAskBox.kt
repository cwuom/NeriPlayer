package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.overlay.dialogEdgeFade
import moe.ouom.neriplayer.ui.component.overlay.useCompactAlertLayout
import moe.ouom.neriplayer.ui.screen.mod.page.PageInset
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 屏幕中间的样子。只问一句话时图片放在最上面，还有列表或表单时跟着内容一起滚动，不占住地方 */
@Composable
internal fun ModAskBox(state: ModAskState) {
    val dialog = state.dialog
    val compact = useCompactAlertLayout()
    val top = modAskTop(state, compact)
    // 横屏时标题在图标右边，文字都靠左
    val centered = top != null && !compact
    val second = dialog.buttons.getOrNull(1)
    val blocks = state.page
    if (blocks != null) ModAskPageEffects(blocks, state.ask::reply)
    MiuixSettingsDialog(
        onDismissRequest = { state.ask.reply(null) },
        icon = top,
        title = { Text(dialog.title, Modifier.semantics { heading() }, textAlign = if (centered) TextAlign.Center else TextAlign.Start) },
        text = {
            val scroll = rememberLazyListState()
            Column(Modifier.fillMaxWidth()) {
                ModAskByline(state.ask.modName, dialog.owner, dialog.icon.takeIf { top != null }, Modifier.padding(bottom = 12.dp), centered)
                ModAskContent(
                    state, if (blocks == null) ModAskCards.Box else ModAskCards.box(PageInset), scroll,
                    Modifier.then(if (blocks == null) Modifier else Modifier.outset(PageInset)).heightIn(max = 420.dp)
                        .dialogEdgeFade({ scroll.canScrollBackward }, { scroll.canScrollForward }),
                    picture = dialog.image?.takeIf { !state.plain }, centered = centered
                ) { state.ask.reply(it.answer) }
            }
        },
        confirmButton = { if (state.needsButton) ModAskMainButton(state, onAnswer = state.ask::reply) },
        neutralButton = if (second == null) null else {
            {
                MiuixSettingsTextButton({ state.ask.reply(state.answer(second)) }, enabled = state.complete, destructive = second.danger) {
                    Text(second.title)
                }
            }
        },
        dismissButton = {
            MiuixSettingsTextButton({ state.ask.reply(null) }) { Text(dialog.cancel.ifBlank { stringResource(CoreCommonR.string.action_cancel) }) }
        }
    )
}

/** 标题上面的图片或图标。横屏很矮，那里只放得下小的 */
@Composable
private fun modAskTop(state: ModAskState, compact: Boolean): (@Composable () -> Unit)? {
    val dialog = state.dialog
    val image = dialog.image
    return when {
        image != null && !state.plain -> null
        image != null -> {
            { ModAskPicture(image, if (compact) Modifier.size(56.dp) else pictureSize(image.wide), corner = if (compact) 12.dp else 18.dp) }
        }
        else -> dialog.icon?.let { icon ->
            { ModAskIcon(icon, dialog.owner, danger = dialog.buttons.firstOrNull()?.danger == true, size = if (compact) 36.dp else 52.dp) }
        }
    }
}

private fun pictureSize(wide: Boolean): Modifier = if (wide) Modifier.fillMaxWidth().aspectRatio(MOD_PICTURE_RATIO) else Modifier.size(132.dp)
