package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.ui.component.common.NeriSwitch
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

/** 每个来源一个固定的颜色，比例条、数字和列表里的标注都用它 */
internal val ImportNeteaseColor = Color(0xFFE5484D)
internal val ImportBilibiliColor = Color(0xFF1C9FDD)
internal val ImportUncertainColor = Color(0xFFD98A0B)

internal fun ImportMatchSource.tint(): Color = when (this) {
    ImportMatchSource.NETEASE -> ImportNeteaseColor
    ImportMatchSource.BILIBILI -> ImportBilibiliColor
}

internal val ImportPagePadding = 20.dp

/** 卡片内外的文字共用一条左边线 */
internal val ImportTextInset = 18.dp

/** 页面上部两团很淡的柔光，颜色取自主题 */
@Composable
internal fun ImportBackdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val strength = if (NeriDesign.isClean) 0.55f else 0.8f
    Box(
        modifier = modifier.fillMaxWidth().height(460.dp).drawBehind {
            drawRect(
                Brush.radialGradient(
                    colors = listOf(colors.primary.copy(alpha = 0.22f * strength), Color.Transparent),
                    center = Offset(size.width * 0.1f, size.height * 0.04f),
                    radius = size.width * 0.9f
                )
            )
            drawRect(
                Brush.radialGradient(
                    colors = listOf(colors.tertiary.copy(alpha = 0.18f * strength), Color.Transparent),
                    center = Offset(size.width * 1.02f, size.height * 0.34f),
                    radius = size.width * 0.72f
                )
            )
        }
    )
}

/** 沿用设置页的卡片外观 */
@Composable
internal fun ImportCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    MiuixSettingsSectionCard(modifier = modifier) {
        Column(
            // 卡片自带 4dp 横向和 8dp 纵向内边距
            modifier = Modifier.fillMaxWidth().padding(horizontal = ImportTextInset - 4.dp, vertical = 6.dp),
            content = content
        )
    }
}

@Composable
internal fun ImportCover(
    url: String?,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    dimmed: Boolean = false,
    shape: Shape = NeriDesign.tokens.coverSmallShape
) {
    val colors = MaterialTheme.colorScheme
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    Box(
        modifier = modifier.size(size).clip(shape).background(colors.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = colors.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(size * 0.42f)
        )
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = offlineCachedImageRequest(LocalContext.current, url, sizePx = sizePx),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = if (dimmed) 0.42f else 1f,
                modifier = Modifier.size(size)
            )
        }
    }
}

/** 整行是一个开关，读屏能读到名称和状态 */
@Composable
internal fun ImportSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        NeriSwitch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun ImportProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(fraction, spring(), label = "playlist-import-progress")
    LinearProgressIndicator(
        progress = { shown },
        modifier = modifier.height(4.dp).clip(CircleShape),
        strokeCap = StrokeCap.Round,
        trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
        gapSize = 0.dp,
        drawStopIndicator = {}
    )
}
