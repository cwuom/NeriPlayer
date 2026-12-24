package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.dialog.ModDialogField
import moe.ouom.neriplayer.mod.dialog.ModDialogImage
import moe.ouom.neriplayer.mod.dialog.ModDialogItem
import moe.ouom.neriplayer.ui.component.common.NeriSearchField
import moe.ouom.neriplayer.ui.component.control.Checkbox
import moe.ouom.neriplayer.ui.component.control.RadioButton
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.control.cleanCardColor
import moe.ouom.neriplayer.ui.component.overlay.SheetCardInset
import moe.ouom.neriplayer.ui.component.overlay.SheetRowInset
import moe.ouom.neriplayer.ui.component.overlay.drawHairline
import moe.ouom.neriplayer.ui.component.overlay.sheetHairlineColor
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.ModSettingRows
import moe.ouom.neriplayer.ui.screen.mod.page.modContent
import moe.ouom.neriplayer.ui.theme.NeriDesign

private val RowIconSize = 22.dp
private val RowIconGap = 14.dp

/** 弹窗和面板里的行长得一样，只有卡片离边缘多远、什么底色、圆角多大不同 */
@Immutable
internal class ModAskCards(val inset: Dp, val color: Color, val corner: Dp) {
    /** 标题和说明文字与卡片里的文字对齐 */
    val textInset: Dp get() = inset + SheetRowInset

    fun row(first: Boolean, last: Boolean): Modifier {
        val top = if (first) corner else 0.dp
        val bottom = if (last) corner else 0.dp
        return Modifier.fillMaxWidth().padding(horizontal = inset).clip(RoundedCornerShape(top, top, bottom, bottom)).background(color)
    }

    companion object {
        val Box: ModAskCards
            @Composable get() = box(0.dp)

        /** 有内容块时正文两边放宽了，卡片跟着往里让 */
        @Composable
        fun box(inset: Dp): ModAskCards =
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f).let { color -> remember(color, inset) { ModAskCards(inset, color, 16.dp) } }

        val Sheet: ModAskCards
            @Composable get() {
                val clean = NeriDesign.isClean
                val color = if (clean) cleanCardColor else MaterialTheme.colorScheme.surfaceContainerHigh
                return remember(color, clean) { ModAskCards(SheetCardInset, color, if (clean) 20.dp else 24.dp) }
            }
    }
}

/** 说明、图片和所有的行放在同一个列表里滚动，几百行也只画看得到的那几行。[centered] 时说明跟着图标居中 */
@Composable
internal fun ModAskContent(
    state: ModAskState, cards: ModAskCards, scroll: LazyListState, modifier: Modifier = Modifier, picture: ModDialogImage? = null,
    centered: Boolean = false, onPick: (ModDialogItem) -> Unit
) = Column(modifier.then(state.dialog.owner?.let { Modifier.modContent(it.id) } ?: Modifier)) {
    if (state.searchable) NeriSearchField(
        state.query, { state.query = it }, stringResource(CoreCommonR.string.mod_dialog_search),
        Modifier.fillMaxWidth().padding(horizontal = cards.inset).padding(bottom = 10.dp)
    )
    val page = state.page
    if (page == null) ModAskList(state, null, cards, scroll, picture, centered, onPick)
    else ModAskPageBox(state, page, scroll) { blocks -> ModAskList(state, blocks, cards, scroll, picture, centered, onPick) }
}

@Composable
private fun ModAskList(
    state: ModAskState, blocks: ModAskScene?, cards: ModAskCards, scroll: LazyListState, picture: ModDialogImage?, centered: Boolean,
    onPick: (ModDialogItem) -> Unit
) {
    val query = state.query
    val rows = remember(state, query) { state.rows(query) }
    LazyColumn(Modifier.fillMaxWidth(), scroll, contentPadding = PaddingValues(bottom = 4.dp)) {
        if (query.isBlank()) {
            if (picture != null) item(key = "picture") { ModAskListPicture(picture, cards) }
            if (state.dialog.message.isNotBlank()) item(key = "message") { ModAskMessage(state.dialog.message, cards, centered, spaced = !state.plain) }
            if (blocks != null) askBlocks(blocks)
        }
        items(rows, key = ModAskRow::key, contentType = { it::class }) { row ->
            when (row) {
                is ModAskRow.Heading -> ModAskHeading(row.title, cards)
                is ModAskRow.Control -> ModAskControl(state, row, cards)
                is ModAskRow.ChoiceTitle -> ModAskChoiceTitle(state, row.choice, cards, rows, gap = if (row === rows.first()) 0.dp else 12.dp)
                is ModAskRow.Option -> ModAskOption(state, row, cards, onPick)
            }
        }
        items(state.ask.lines, contentType = { "line" }) { ModAskLine(it, cards) }
        if (rows.isEmpty() && query.isNotBlank()) item(key = "nothing") {
            Text(
                stringResource(CoreCommonR.string.search_no_result), Modifier.fillMaxWidth().padding(vertical = 28.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun ModAskListPicture(image: ModDialogImage, cards: ModAskCards) = Box(
    Modifier.fillMaxWidth().padding(horizontal = cards.inset).padding(bottom = 14.dp), contentAlignment = Alignment.Center
) { ModAskPicture(image, if (image.wide) Modifier.fillMaxWidth().aspectRatio(MOD_PICTURE_RATIO) else Modifier.size(132.dp), cards.corner) }

@Composable
private fun ModAskMessage(message: String, cards: ModAskCards, centered: Boolean, spaced: Boolean) = Text(
    message, Modifier.fillMaxWidth().padding(horizontal = if (cards.inset > 0.dp) cards.inset + 4.dp else 0.dp).padding(bottom = if (spaced) 14.dp else 0.dp),
    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
    textAlign = if (centered) TextAlign.Center else TextAlign.Start
)

/** 每条只占一行，名字再长也不会把别的挤出去 */
@Composable
private fun ModAskLine(line: String, cards: ModAskCards) = Text(
    line, Modifier.fillMaxWidth().padding(horizontal = if (cards.inset > 0.dp) cards.inset + 4.dp else 0.dp, vertical = 4.dp),
    color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium
)

/** 弹窗里的默认文字颜色偏淡，控件的名字要和列表里的行一样清楚 */
@Composable
private fun ModAskControl(state: ModAskState, row: ModAskRow.Control, cards: ModAskCards) = Column(cards.row(row.first, row.last).padding(vertical = 4.dp)) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        ModSettingRows(listOf(row.setting), state.answers, live = true) { key, value -> state.answers[key] = value }
    }
}

@Composable
private fun ModAskHeading(title: String, cards: ModAskCards) = Text(
    title, Modifier.fillMaxWidth().padding(horizontal = cards.textInset).padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge
)

@Composable
private fun ModAskChoiceTitle(state: ModAskState, choice: ModDialogField.Choice, cards: ModAskCards, rows: List<ModAskRow>, gap: Dp) = Row(
    Modifier.fillMaxWidth().padding(start = cards.textInset, end = cards.inset).padding(top = gap, bottom = 6.dp).heightIn(min = 40.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.weight(1f)) {
        Text(choice.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        val count = state.count(choice)
        val note = when {
            !choice.multiple -> choice.description
            count < choice.min -> stringResource(CoreCommonR.string.mod_dialog_pick_least, choice.min)
            choice.max < choice.options.count { !it.heading } -> stringResource(CoreCommonR.string.mod_dialog_picked_of, count, choice.max)
            else -> stringResource(CoreCommonR.string.mod_dialog_picked, count)
        }
        for (line in listOf(choice.description.takeIf { choice.multiple }.orEmpty(), note)) {
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
    val shown = remember(rows, choice) { rows.mapNotNull { row -> (row as? ModAskRow.Option)?.takeIf { it.choice === choice }?.index } }
    // 有数量上限时全选没有意义
    if (choice.multiple && choice.max >= choice.options.count { !it.heading } && shown.size > 1) {
        val all = shown.all { state.isPicked(choice, it) }
        TextButton(onClick = { state.pickAll(choice, shown, !all) }) {
            Text(stringResource(if (all) CoreCommonR.string.action_deselect_all else CoreCommonR.string.action_select_all))
        }
    }
}

@Composable
private fun ModAskOption(state: ModAskState, row: ModAskRow.Option, cards: ModAskCards, onPick: (ModDialogItem) -> Unit) {
    val context = LocalContext.current
    val choice = row.choice
    val picked = choice != null && state.isPicked(choice, row.index)
    val enabled = choice == null || state.canPick(choice, row.index)
    val tap = {
        context.performHapticFeedback()
        if (choice == null) onPick(row.item) else state.toggle(choice, row.index)
    }
    val touch = when {
        choice == null -> Modifier.clickable(role = Role.Button, onClick = tap)
        choice.multiple -> Modifier.toggleable(picked, enabled, Role.Checkbox) { tap() }
        else -> Modifier.selectable(picked, role = Role.RadioButton, onClick = tap)
    }
    val textStart = SheetRowInset + if (row.item.icon == null) 0.dp else RowIconSize + RowIconGap
    Row(
        cards.row(row.first, row.last).drawHairline(sheetHairlineColor, textStart) { !row.first }.then(touch)
            .heightIn(min = 54.dp).padding(horizontal = SheetRowInset, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val colors = MaterialTheme.colorScheme
        val ink = colors.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
        row.item.icon?.let { icon ->
            CompositionLocalProvider(LocalContentColor provides ink) { ModAskGlyph(icon, RowIconSize, Modifier.padding(end = RowIconGap)) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.item.title, color = ink, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (row.item.detail.isNotBlank()) Text(
                row.item.detail, color = colors.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f), style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        if (choice != null) Box(Modifier.padding(start = 12.dp)) {
            if (choice.multiple) Checkbox(picked, onCheckedChange = null, enabled = enabled) else RadioButton(picked, onClick = null)
        }
    }
}
