package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.page.BarsBlock
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.DividerBlock
import moe.ouom.neriplayer.mod.page.EmptyBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.ImageBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModPagedBlock
import moe.ouom.neriplayer.mod.page.NoteBlock
import moe.ouom.neriplayer.mod.page.PageInputKind
import moe.ouom.neriplayer.mod.page.PageTextStyle
import moe.ouom.neriplayer.mod.page.PageTone
import moe.ouom.neriplayer.mod.page.ProgressBlock
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.SliderBlock
import moe.ouom.neriplayer.mod.page.SpaceBlock
import moe.ouom.neriplayer.mod.page.StatsBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TabsBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.ui.screen.mod.modTileColor
import moe.ouom.neriplayer.ui.screen.mod.modTileInk
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 只占列表里一项的内容块。能往下翻的几种在 PageLists 里 */
@Composable
internal fun PageBlock(slot: PageSlot, scene: PageScene) = when (val block = slot.block) {
    is SwitchBlock, is SelectBlock, is SliderBlock, is ProgressBlock, is BarsBlock -> PagePanelBlock(slot, scene)
    is InputBlock -> if (block.kind == PageInputKind.Search) PageSearch(block, scene) else PagePanelBlock(slot, scene)
    is TabsBlock -> PageTabs(block, scene)
    is ModPagedBlock -> Unit
    else -> PageContentBlock(block, scene)
}

@Composable
private fun PagePanelBlock(slot: PageSlot, scene: PageScene) = PagePanel(first = !slot.joinsPrevious, last = !slot.joinsNext) {
    when (val block = slot.block) {
        is SwitchBlock -> PageSwitch(block, scene)
        is SelectBlock -> PageSelect(block, scene)
        is SliderBlock -> PageSlider(block, scene)
        is InputBlock -> PageInput(block, scene)
        is ProgressBlock -> PageProgress(block)
        is BarsBlock -> PageBars(block)
        else -> Unit
    }
}

@Composable
private fun PageContentBlock(block: ModBlock, scene: PageScene) = when (block) {
    is HeadingBlock -> PageHeading(block, scene)
    is TextBlock -> PageText(block)
    is NoteBlock -> PageNote(block, scene)
    is ImageBlock -> PageImage(block, scene)
    is ButtonsBlock -> PageButtons(block, scene)
    is StatsBlock -> PageStats(block, scene.width)
    is DividerBlock -> HorizontalDivider(Modifier.padding(horizontal = PageInset), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    is SpaceBlock -> Spacer(Modifier.height(block.size.dp))
    is EmptyBlock -> PageMessage(block.title, block.detail, rememberModIcon(block.icon)) { block.button?.let { PageButton(it, scene) } }
    else -> Unit
}

@Composable
private fun PageHeading(block: HeadingBlock, scene: PageScene) = Row(
    Modifier.fillMaxWidth().padding(start = PageInset + 4.dp, end = PageInset).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically
) {
    Column(Modifier.weight(1f).padding(end = 8.dp)) {
        Text(block.text, style = MaterialTheme.typography.titleLarge)
        if (block.detail.isNotEmpty()) Text(
            block.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    block.button?.let { PageButton(it, scene) }
}

@Composable
private fun PageText(block: TextBlock) {
    val modifier = Modifier.fillMaxWidth().padding(horizontal = PageInset + 4.dp)
    if (block.selectable) SelectionContainer(modifier) { PageWords(block, Modifier) } else PageWords(block, modifier)
}

@Composable
private fun PageWords(block: TextBlock, modifier: Modifier) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val align = if (block.centered) TextAlign.Center else null
    when (block.style) {
        PageTextStyle.Body -> Text(block.text, modifier, style = type.bodyLarge, textAlign = align)
        PageTextStyle.Title -> Text(block.text, modifier, style = type.titleMedium, textAlign = align)
        PageTextStyle.Caption -> Text(block.text, modifier, style = type.bodySmall, color = colors.onSurfaceVariant, textAlign = align)
        PageTextStyle.Code -> Text(
            block.text, modifier.clip(RoundedCornerShape(12.dp)).background(colors.onSurface.copy(alpha = 0.06f)).padding(12.dp),
            style = type.bodySmall, fontFamily = FontFamily.Monospace
        )
    }
}

private class NoteLook(val icon: ImageVector, val container: Color, val content: Color)

/** 成功和提醒不能跟着主题色变，换成蓝色或者紫色就看不出是什么意思了 */
@Composable
private fun noteLook(tone: PageTone): NoteLook = with(MaterialTheme.colorScheme) {
    val dark = surface.luminance() < 0.5f
    when (tone) {
        PageTone.Info -> NoteLook(Icons.Outlined.Info, secondaryContainer, onSecondaryContainer)
        PageTone.Success -> NoteLook(Icons.Outlined.CheckCircleOutline, modTileColor(SUCCESS_HUE, dark), modTileInk(SUCCESS_HUE, dark))
        PageTone.Warning -> NoteLook(Icons.Outlined.WarningAmber, modTileColor(WARNING_HUE, dark), modTileInk(WARNING_HUE, dark))
        PageTone.Error -> NoteLook(Icons.Outlined.ErrorOutline, errorContainer, onErrorContainer)
    }
}

@Composable
private fun PageNote(block: NoteBlock, scene: PageScene) {
    val look = noteLook(block.tone)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = PageInset).clip(NeriDesign.tokens.cardShape).background(look.container).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(look.icon, contentDescription = null, Modifier.size(22.dp), tint = look.content)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (block.title.isNotEmpty()) Text(block.title, style = MaterialTheme.typography.titleSmall, color = look.content)
            if (block.text.isNotEmpty()) Text(block.text, style = MaterialTheme.typography.bodyMedium, color = look.content)
            block.button?.let { PageButton(it, scene, Modifier.padding(top = 6.dp)) }
        }
    }
}

@Composable
private fun PageImage(block: ImageBlock, scene: PageScene) = Column(
    Modifier.fillMaxWidth().padding(horizontal = PageInset), horizontalAlignment = Alignment.CenterHorizontally
) {
    // 很高的图按比例缩小，平板上的横图裁掉上下，都不会占满一屏
    val full = scene.width - PageInset * 2
    val width = if (block.ratio < 1f) minOf(full, TallestImage * block.ratio) else full
    PagePicture(
        block.url, IMAGE_PIXELS, scene.offlineMode, NeriDesign.tokens.coverLargeShape,
        Modifier.size(width, if (block.ratio < 1f) width / block.ratio else minOf(width / block.ratio, WidestImage)),
        onClick = block.action?.let { { scene.page.act(it) } }
    ) {
        if (block.url == null) Icon(
            Icons.Outlined.BrokenImage, contentDescription = null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (block.caption.isNotEmpty()) Text(
        block.caption, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
    )
}

/** 单独一个按钮占满一行，几个按钮按各自的宽度排，放不下就换行 */
@Composable
private fun PageButtons(block: ButtonsBlock, scene: PageScene) {
    val single = block.items.singleOrNull()
    if (single != null) Box(Modifier.fillMaxWidth().padding(horizontal = PageInset), contentAlignment = Alignment.Center) {
        PageButton(single, scene, Modifier.widthIn(max = 480.dp).fillMaxWidth())
    } else FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = PageInset), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) { block.items.forEach { PageButton(it, scene) } }
}

private const val IMAGE_PIXELS = 1_080
private val TallestImage = 480.dp
private val WidestImage = 300.dp
private const val SUCCESS_HUE = 140f
private const val WARNING_HUE = 42f
