package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.mod.page.PageParagraph
import moe.ouom.neriplayer.mod.page.PageSpan
import moe.ouom.neriplayer.mod.page.PageTextAlign
import moe.ouom.neriplayer.mod.page.PageTextStyle
import moe.ouom.neriplayer.mod.page.ParagraphKind
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.ui.component.focus.readingStop
import moe.ouom.neriplayer.ui.viewmodel.mod.ModPageViewModel

/** 一段文字。直接写在页面上时占满一行，装在别的内容块里时只占它需要的地方 */
@Composable
internal fun PageText(block: TextBlock, scene: PageScene, modifier: Modifier = Modifier) {
    val nested = LocalPageInset.current == 0.dp
    val outer = (if (nested) modifier else modifier.fillMaxWidth().padding(horizontal = wordInset)).readingStop(block.length)
    val boxed = outer.pageBox(block.box)
    OnPageFill(block.box) {
        if (block.selectable) SelectionContainer(boxed) { PageWords(block, scene, Modifier) } else PageWords(block, scene, boxed)
    }
}

private val TextBlock.length: Int get() = if (rich.isEmpty()) text.length else rich.sumOf { it.text.length }

@Composable
private fun PageWords(block: TextBlock, scene: PageScene, modifier: Modifier) {
    if (block.rich.isNotEmpty()) return RichWords(block, scene, modifier)
    val look = wordLook(block)
    val lines = if (block.look.lines == 0) Int.MAX_VALUE else block.look.lines
    if (block.style != PageTextStyle.Code) return Text(block.text, modifier, style = look, maxLines = lines, overflow = TextOverflow.Ellipsis)
    Text(
        block.text, modifier.clip(RoundedCornerShape(12.dp)).background(LocalContentColor.current.copy(alpha = 0.06f)).padding(12.dp),
        style = look, maxLines = lines, overflow = TextOverflow.Ellipsis
    )
}

/** 字号、粗细、颜色和对齐。只写了字号时行高跟着放大，不然大字会挤在一起 */
@Composable
private fun wordLook(block: TextBlock): TextStyle {
    val type = MaterialTheme.typography
    val base = when (block.style) {
        PageTextStyle.Body -> type.bodyLarge
        PageTextStyle.Title -> type.titleMedium
        PageTextStyle.Caption -> type.bodySmall
        PageTextStyle.Code -> type.bodySmall.copy(fontFamily = FontFamily.Monospace)
    }
    val ink = block.look.color?.let(MaterialTheme.colorScheme::inkOf) ?: if (block.style == PageTextStyle.Caption) quietInk else LocalContentColor.current
    return base.merge(TextStyle(color = ink, fontWeight = block.look.weight?.let(::FontWeight), textAlign = alignOf(block))).sized(block.look.size)
}

private fun TextStyle.sized(size: Float?): TextStyle = if (size == null) this else copy(fontSize = size.sp, lineHeight = (size * LINE_HEIGHT).sp)

private fun alignOf(block: TextBlock): TextAlign = when (block.look.align) {
    PageTextAlign.Start -> TextAlign.Start
    PageTextAlign.Center -> TextAlign.Center
    PageTextAlign.End -> TextAlign.End
    null -> if (block.centered) TextAlign.Center else TextAlign.Unspecified
}

@Composable
private fun RichWords(block: TextBlock, scene: PageScene, modifier: Modifier) {
    val single = block.rich.singleOrNull()
    if (single != null) return RichParagraph(single, block, scene, modifier)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) { block.rich.forEach { RichParagraph(it, block, scene, Modifier) } }
}

@Composable
private fun RichParagraph(paragraph: PageParagraph, block: TextBlock, scene: PageScene, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val words = remember(paragraph, scheme, scene.page) { richWords(paragraph, scheme, scene.page) }
    val look = wordLook(block)
    val lines = if (block.look.lines == 0) Int.MAX_VALUE else block.look.lines
    val text: @Composable (Modifier, TextStyle) -> Unit = { place, style -> Text(words, place, style = style, maxLines = lines, overflow = TextOverflow.Ellipsis) }
    when (paragraph.kind) {
        ParagraphKind.Body -> text(modifier, look)
        ParagraphKind.Heading -> text(modifier.semantics { heading() }, headingLook(paragraph.level).copy(color = look.color, textAlign = look.textAlign))
        ParagraphKind.Item -> Row(modifier.padding(start = (paragraph.level * 16).dp), Arrangement.spacedBy(8.dp)) {
            Text(paragraph.marker, style = look.copy(color = quietInk))
            text(Modifier.weight(1f, fill = false), look)
        }
        ParagraphKind.Quote -> {
            val bar = scheme.primary
            text(
                modifier.drawBehind { drawRoundRect(bar, size = Size(3.dp.toPx(), size.height), cornerRadius = CornerRadius(2.dp.toPx())) }
                    .padding(start = 14.dp),
                look.copy(color = quietInk)
            )
        }
        ParagraphKind.Code -> text(
            modifier.clip(RoundedCornerShape(12.dp)).background(LocalContentColor.current.copy(alpha = 0.06f)).padding(12.dp),
            MaterialTheme.typography.bodySmall.copy(color = look.color, fontFamily = FontFamily.Monospace)
        )
    }
}

@Composable
private fun headingLook(level: Int): TextStyle = with(MaterialTheme.typography) {
    when (level) {
        1 -> headlineSmall
        2 -> titleLarge
        else -> titleMedium
    }
}

/** 每一段套上自己的样子，链接和写了 `onClick` 的可以单独点 */
internal fun richWords(paragraph: PageParagraph, scheme: ColorScheme, page: ModPageViewModel): AnnotatedString = buildAnnotatedString {
    paragraph.spans.forEach { span ->
        val open = span.action?.let { { page.act(it) } } ?: span.url?.let { { page.openLink(it) } }
        val look = spanLook(span, scheme, linked = open != null)
        if (open == null) withStyle(look) { append(span.text) }
        else withLink(LinkAnnotation.Clickable(span.text.take(MAX_TAG_CHARS), TextLinkStyles(look)) { open() }) { append(span.text) }
    }
}

internal fun spanLook(span: PageSpan, scheme: ColorScheme, linked: Boolean) = SpanStyle(
    color = span.color?.let(scheme::inkOf) ?: if (linked) scheme.primary else Color.Unspecified,
    fontSize = span.size?.sp ?: TextUnit.Unspecified,
    fontWeight = if (span.bold) FontWeight.SemiBold else null,
    fontStyle = if (span.italic) FontStyle.Italic else null,
    fontFamily = if (span.code) FontFamily.Monospace else null,
    // 中文没有等宽字体，不垫底色就看不出这几个字是代码
    background = if (span.code) scheme.onSurface.copy(alpha = 0.07f) else Color.Unspecified,
    textDecoration = decorationOf(span)
)

private fun decorationOf(span: PageSpan): TextDecoration? =
    listOfNotNull(TextDecoration.Underline.takeIf { span.underline }, TextDecoration.LineThrough.takeIf { span.strike })
        .takeIf(List<TextDecoration>::isNotEmpty)?.let(TextDecoration::combine)

private const val LINE_HEIGHT = 1.35f
private const val MAX_TAG_CHARS = 60
