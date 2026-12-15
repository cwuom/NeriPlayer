package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.core.net.toUri
import moe.ouom.neriplayer.core.update.AppUpdateNoteBlock
import moe.ouom.neriplayer.core.update.AppUpdateNoteStyle
import moe.ouom.neriplayer.core.update.AppUpdateNoteText
import moe.ouom.neriplayer.util.platform.tryStartActivity

internal data class AppUpdateNoteTextStyles(val code: SpanStyle, val link: TextLinkStyles)

/** 按 Markdown 语义渲染更新说明：标题、嵌套列表、引用、代码和行内样式都保留 */
@Composable
internal fun AppUpdateMarkdownNotes(blocks: List<AppUpdateNoteBlock>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val openLink = remember(context) {
        { url: String -> context.tryStartActivity(Intent(Intent.ACTION_VIEW, url.toUri())); Unit }
    }
    MarkdownBlocks(blocks, depth = 0, openLink, modifier, spacing = 10)
}

@Composable
private fun MarkdownBlocks(
    blocks: List<AppUpdateNoteBlock>,
    depth: Int,
    openLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    spacing: Int = 6
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing.dp)) {
        blocks.forEachIndexed { index, block -> MarkdownBlock(block, depth, openLink, leading = index == 0) }
    }
}

@Composable
private fun MarkdownBlock(block: AppUpdateNoteBlock, depth: Int, openLink: (String) -> Unit, leading: Boolean) {
    val colors = MaterialTheme.colorScheme
    when (block) {
        is AppUpdateNoteBlock.Heading -> MarkdownText(
            content = block.content,
            style = headingStyle(block.level),
            color = colors.onSurface,
            openLink = openLink,
            // 标题和上一节内容拉开距离，读起来像分节而不是又一行正文
            modifier = Modifier
                .padding(top = if (leading) 0.dp else 6.dp)
                .semantics { heading() }
        )
        is AppUpdateNoteBlock.Paragraph ->
            MarkdownText(block.content, MaterialTheme.typography.bodyMedium, colors.onSurfaceVariant, openLink)
        is AppUpdateNoteBlock.ListBlock -> MarkdownList(block, depth, openLink)
        is AppUpdateNoteBlock.Quote -> MarkdownQuote(block, depth, openLink)
        is AppUpdateNoteBlock.CodeBlock -> MarkdownCodeBlock(block.code)
        AppUpdateNoteBlock.Rule -> HorizontalDivider(color = colors.onSurface.copy(alpha = 0.08f))
    }
}

@Composable
private fun headingStyle(level: Int): TextStyle {
    val typography = MaterialTheme.typography
    val base = when (level) {
        1 -> typography.titleMedium
        2 -> typography.titleSmall
        else -> typography.bodyMedium
    }
    return base.copy(fontWeight = FontWeight.SemiBold)
}

@Composable
private fun MarkdownList(list: AppUpdateNoteBlock.ListBlock, depth: Int, openLink: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        list.items.forEachIndexed { index, item ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val start = list.start
                if (start == null) BulletMarker(depth) else OrderedMarker(start + index)
                MarkdownBlocks(item, depth + 1, openLink, Modifier.weight(1f))
            }
        }
    }
}

/** 与 GitHub 一样按层级换圆点、空心圆和方块，嵌套关系一眼能看出来 */
@Composable
private fun BulletMarker(depth: Int) {
    val color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
    val marker = Modifier
        .padding(top = 8.dp)
        .size(5.dp)
    when (depth % 3) {
        0 -> Box(marker.background(color, CircleShape))
        1 -> Box(marker.border(1.dp, color, CircleShape))
        else -> Box(marker.background(color, RoundedCornerShape(1.dp)))
    }
}

@Composable
private fun OrderedMarker(number: Int) {
    Text(
        text = "$number.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        textAlign = TextAlign.End,
        modifier = Modifier.widthIn(min = 18.dp)
    )
}

@Composable
private fun MarkdownQuote(quote: AppUpdateNoteBlock.Quote, depth: Int, openLink: (String) -> Unit) {
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp))
        )
        MarkdownBlocks(quote.blocks, depth, openLink, Modifier.weight(1f))
    }
}

@Composable
private fun MarkdownCodeBlock(code: String) {
    Text(
        text = code,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurface,
        softWrap = false,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .horizontalScroll(rememberScrollState())
            .padding(10.dp)
    )
}

@Composable
private fun MarkdownText(
    content: AppUpdateNoteText,
    style: TextStyle,
    color: Color,
    openLink: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val styles = remember(colors.primary, colors.onSurface) {
        AppUpdateNoteTextStyles(
            code = SpanStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 0.9.em,
                background = colors.onSurface.copy(alpha = 0.08f)
            ),
            // 下划线让链接不只靠颜色区分
            link = TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline))
        )
    }
    val text = remember(content, styles, openLink) { content.toAnnotatedString(styles, openLink) }
    Text(text = text, style = style, color = color, modifier = modifier)
}

internal fun AppUpdateNoteText.toAnnotatedString(
    styles: AppUpdateNoteTextStyles,
    openLink: (String) -> Unit
): AnnotatedString = buildAnnotatedString {
    append(text)
    spans.forEach { span ->
        when (span.style) {
            AppUpdateNoteStyle.Bold -> addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), span.start, span.end)
            AppUpdateNoteStyle.Italic -> addStyle(SpanStyle(fontStyle = FontStyle.Italic), span.start, span.end)
            AppUpdateNoteStyle.Strikethrough ->
                addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), span.start, span.end)
            AppUpdateNoteStyle.Code -> addStyle(styles.code, span.start, span.end)
            AppUpdateNoteStyle.Link -> span.url?.let { url ->
                addLink(LinkAnnotation.Url(url, styles.link) { openLink(url) }, span.start, span.end)
            }
        }
    }
}
