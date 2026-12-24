package moe.ouom.neriplayer.ui.screen.mod.page

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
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
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.mod.page.BarsBlock
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.ChipsBlock
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.DividerBlock
import moe.ouom.neriplayer.mod.page.EmptyBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.HeroBlock
import moe.ouom.neriplayer.mod.page.IconBlock
import moe.ouom.neriplayer.mod.page.ImageBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.NoteBlock
import moe.ouom.neriplayer.mod.page.PageInputKind
import moe.ouom.neriplayer.mod.page.PageTone
import moe.ouom.neriplayer.mod.page.PagerBlock
import moe.ouom.neriplayer.mod.page.ProgressBlock
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.SliderBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.SpaceBlock
import moe.ouom.neriplayer.mod.page.StatsBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TabsBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.page.ViewBlock
import moe.ouom.neriplayer.mod.page.ViewSize
import moe.ouom.neriplayer.mod.page.ViewStyle
import moe.ouom.neriplayer.ui.screen.mod.modTileColor
import moe.ouom.neriplayer.ui.screen.mod.modTileInk
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** 只占列表里一项的内容块。能往下翻的几种在 PageLists 里 */
@Composable
internal fun PageBlock(slot: PageSlot, scene: PageScene) = when (val block = slot.block) {
    is SwitchBlock, is SelectBlock, is SliderBlock, is ProgressBlock, is BarsBlock, is ChartBlock -> PagePanelBlock(slot, scene)
    is InputBlock -> if (block.kind == PageInputKind.Search) PageSearch(block, scene) else PagePanelBlock(slot, scene)
    is TabsBlock -> PageTabs(block, scene)
    is ChipsBlock -> PageChips(block, scene)
    is PagerBlock -> PagerTabs(block, scene)
    is SongsBlock -> scene.songs?.let { PageSongGroup(block, it, scene) }
    is CoversBlock -> PageCoverShelf(block, scene)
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
        is ChartBlock -> PageChart(block)
        else -> Unit
    }
}

@Composable
private fun PageContentBlock(block: ModBlock, scene: PageScene) = when (block) {
    is HeadingBlock -> PageHeading(block, scene)
    is TextBlock -> PageText(block, scene)
    is HeroBlock -> PageHero(block, scene)
    is ViewBlock -> PageView(block, scene, viewSides(block, scene))
    is IconBlock -> PageIcon(block, scene, Modifier.padding(horizontal = LocalPageInset.current))
    is NoteBlock -> PageNote(block, scene)
    is ImageBlock -> PageImage(block, scene)
    is ButtonsBlock -> PageButtons(block, scene)
    is StatsBlock -> PageStats(block, scene.width)
    is DividerBlock -> HorizontalDivider(Modifier.padding(horizontal = LocalPageInset.current), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    is SpaceBlock -> Spacer(Modifier.height(block.size.dp))
    is EmptyBlock -> PageMessage(block.title, block.detail, rememberModIcon(block.icon)) { block.button?.let { PageButton(it, scene) } }
    else -> Unit
}

/** 平板上内容排在中间，够不到屏幕两边，这时 bleed 就和别的卡片一样宽，带圆角 */
@Composable
private fun viewSides(block: ViewBlock, scene: PageScene): Modifier = when {
    !block.bleed -> Modifier.padding(horizontal = LocalPageInset.current)
    scene.width < PageMaxWidth -> Modifier.fillMaxWidth()
    else -> Modifier.padding(horizontal = LocalPageInset.current).fillMaxWidth().clip(NeriDesign.tokens.cardShape)
}

/** 文字比卡片再往里一点，和卡片里的字对齐。自己定了边距的页面照它说的来，才能和应用的首页一样排齐 */
internal val wordInset: Dp
    @Composable @ReadOnlyComposable
    get() = LocalPageInset.current.let { if (it == PageInset) it + 4.dp else it }

@Composable
private fun PageHeading(block: HeadingBlock, scene: PageScene) {
    val tap = block.action?.let { action -> Modifier.clickable(role = Role.Button) { scene.page.act(action) } }
    Row(
        (tap ?: Modifier).fillMaxWidth().padding(start = wordInset, end = LocalPageInset.current).heightIn(min = if (tap == null) 36.dp else 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            HeadingTitle(block.text, arrow = tap != null)
            if (block.detail.isNotEmpty()) Text(block.detail, style = MaterialTheme.typography.bodySmall, color = quietInk)
        }
        block.button?.let { PageButton(it, scene) }
    }
}

/** 箭头紧跟在标题后面，和应用首页的分区标题一样 */
@Composable
private fun HeadingTitle(text: String, arrow: Boolean) {
    if (!arrow) return Text(text, style = MaterialTheme.typography.titleLarge)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge)
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, Modifier.size(20.dp), tint = quietInk)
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
        Modifier.fillMaxWidth().padding(horizontal = LocalPageInset.current).clip(NeriDesign.tokens.cardShape).background(look.container).padding(16.dp),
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
internal fun PageImage(block: ImageBlock, scene: PageScene, modifier: Modifier = Modifier) {
    if (LocalPageInset.current == 0.dp) return PlacedImage(block, scene, modifier)
    Column(modifier.fillMaxWidth().padding(horizontal = scene.inset), horizontalAlignment = Alignment.CenterHorizontally) {
        // 很高的图按比例缩小，平板上的横图裁掉上下，都不会占满一屏
        val full = scene.inner
        val width = if (block.ratio < 1f) minOf(full, TallestImage * block.ratio) else full
        val size = if (block.box.width != null || block.box.height != null) Modifier
        else Modifier.size(width, if (block.ratio < 1f) width / block.ratio else minOf(width / block.ratio, WidestImage))
        PagePhoto(block, scene, size)
        if (block.caption.isNotEmpty()) PageCaption(block.caption)
    }
}

/** 装在别的内容块里的图：大小由 `style` 决定，没写时占满宽度，按比例定高度 */
@Composable
private fun PlacedImage(block: ImageBlock, scene: PageScene, modifier: Modifier) {
    val box = block.box
    val size = when {
        box.width == null && box.height == null -> Modifier.fillMaxWidth().aspectRatio(box.ratio ?: block.ratio)
        box.ratio != null || box.width != null && box.height != null -> Modifier
        else -> Modifier.aspectRatio(block.ratio, matchHeightConstraintsFirst = box.width == null)
    }
    if (block.caption.isEmpty()) return PagePhoto(block, scene, size, modifier)
    val part = box.width?.part ?: return Captioned(block, scene, size, modifier)
    // 百分比的宽度由图和说明一起占，图在里面占满，两层都写就乘了两遍。外面可能要求占满一行，隔一层才缩得下来
    Box(modifier, Alignment.TopCenter) {
        Captioned(block.copy(box = box.copy(width = ViewSize(part = 1f))), scene, size, Modifier.fillMaxWidth(part))
    }
}

@Composable
private fun Captioned(block: ImageBlock, scene: PageScene, size: Modifier, modifier: Modifier) =
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        PagePhoto(block, scene, size)
        PageCaption(block.caption)
    }

@Composable
private fun PagePhoto(block: ImageBlock, scene: PageScene, size: Modifier, outer: Modifier = Modifier) = PagePicture(
    block.url, IMAGE_PIXELS, scene.offlineMode, photoShape(block.box),
    outer.pageBox(block.box, bare = NeriDesign.tokens.coverLargeShape.takeIf { block.box.blur > 0f }).then(size), onClick = block.action?.let { { scene.page.act(it) } }
) {
    if (block.url == null) Icon(
        Icons.Outlined.BrokenImage, contentDescription = null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 虚化的图在外面裁圆角，在里面裁的话圆角也跟着糊了。Android 12 以前没有虚化，有内边距时图比外面那层小，都要自己裁 */
@Composable @ReadOnlyComposable
private fun photoShape(box: ViewStyle): Shape = when {
    box.blur > 0f && box.padding.isZero && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> RectangleShape
    box.corners.isEmpty() -> NeriDesign.tokens.coverLargeShape
    else -> shapeOf(box.corners)
}

@Composable
private fun PageCaption(text: String) = Text(
    text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = quietInk, textAlign = TextAlign.Center
)

/** 单独一个按钮占满一行，几个按钮按各自的宽度排，放不下就换行 */
@Composable
private fun PageButtons(block: ButtonsBlock, scene: PageScene) {
    val single = block.items.singleOrNull()
    val inset = LocalPageInset.current
    // 装在别的内容块里时按自己的宽度来，想占满由外面那一块说
    if (single != null && inset == 0.dp) PageButton(single, scene)
    else if (single != null) Box(Modifier.fillMaxWidth().padding(horizontal = inset), contentAlignment = Alignment.Center) {
        PageButton(single, scene, Modifier.widthIn(max = 480.dp).fillMaxWidth())
    } else FlowRow(
        Modifier.then(if (inset == 0.dp) Modifier else Modifier.fillMaxWidth()).padding(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) { block.items.forEach { PageButton(it, scene) } }
}

private const val IMAGE_PIXELS = 1_080
private val TallestImage = 480.dp
private val WidestImage = 300.dp
private const val SUCCESS_HUE = 140f
private const val WARNING_HUE = 42f
