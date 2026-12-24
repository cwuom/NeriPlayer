package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.mod.page.BarsBlock
import moe.ouom.neriplayer.mod.page.PageBar
import moe.ouom.neriplayer.mod.page.PageStat
import moe.ouom.neriplayer.mod.page.ProgressBlock
import moe.ouom.neriplayer.mod.page.StatsBlock
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsCardFallbackColor
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion

@Composable
internal fun PageProgress(block: ProgressBlock) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
) {
    val value = block.value
    if (block.title.isNotEmpty() || value != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(block.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        if (value != null) Text(
            "${(value * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary
        )
    }
    if (value == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
        val shown by animateFloatAsState(value, NeriMotion.smooth(), label = "progress")
        LinearProgressIndicator({ shown }, Modifier.fillMaxWidth())
    }
    if (block.detail.isNotEmpty()) PageDetail(block.detail)
}

/** 数字一格一格摆开，手机上一行两三个，平板上四个 */
@Composable
internal fun PageStats(block: StatsBlock, width: Dp) {
    val columns = statColumns(width, block.items.size)
    Column(Modifier.fillMaxWidth().padding(horizontal = LocalPageInset.current), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        block.items.chunked(columns).forEach { row ->
            // 同一行的几格一样高，有没有说明都对得齐
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { PageStatTile(it, Modifier.weight(1f).fillMaxHeight()) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

internal fun statColumns(width: Dp, count: Int): Int = when {
    width >= 600.dp -> count.coerceIn(1, 4)
    count == 3 -> 3
    else -> count.coerceIn(1, 2)
}

@Composable
private fun PageStatTile(stat: PageStat, modifier: Modifier) = Column(
    modifier.clip(NeriDesign.tokens.cardShape).background(settingsCardFallbackColor).padding(horizontal = 14.dp, vertical = 14.dp)
) {
    val colors = MaterialTheme.colorScheme
    rememberModIcon(stat.icon)?.let { Icon(it, contentDescription = null, Modifier.padding(bottom = 10.dp).size(22.dp), tint = colors.primary) }
    val style = MaterialTheme.typography.headlineSmall
    // 带中文的一行比只有数字的高，都按高的留，旁边几格下面的字才在一条线上
    Box(Modifier.heightIn(min = with(LocalDensity.current) { style.fontSize.toDp() * TALL_LINE }), Alignment.CenterStart) {
        // 数字最要紧，一格写不下时先缩小，实在不行才省略
        Text(
            stat.value, style = style.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = style.fontSize)
        )
    }
    Text(stat.title, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (stat.detail.isNotEmpty()) Text(
        stat.detail, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = colors.primary,
        maxLines = 2, overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun PageBars(block: BarsBlock) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
) { block.items.forEach { PageBarRow(it, block.fraction(it)) } }

@Composable
private fun PageBarRow(bar: PageBar, fraction: Float) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(bar.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (bar.label.isNotEmpty()) Text(
            bar.label, Modifier.widthIn(max = 140.dp), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
    val shown = animateFloatAsState(fraction, NeriMotion.smooth(), label = "bar")
    val track = colors.onSurface.copy(alpha = 0.08f)
    val fill = colors.primary
    // 只重画这一条，数值变化时不重新排版
    Spacer(Modifier.fillMaxWidth().height(8.dp).drawBehind {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = radius)
        if (shown.value > 0f) drawRoundRect(fill, size = Size((size.width * shown.value).coerceAtLeast(size.height), size.height), cornerRadius = radius)
    })
}

/** 中文字体的一行差不多有字号的这么多倍高 */
private const val TALL_LINE = 1.5f
