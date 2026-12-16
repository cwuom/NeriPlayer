package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.util.media.offlineCachedImageRequest

/** 每个平台一个固定的色调，深浅主题下都叠在同色的浅底上 */
internal val ImportNeteaseColor = Color(0xFFE5484D)
internal val ImportBilibiliColor = Color(0xFF1C9FDD)
internal val ImportQQColor = Color(0xFF2DBE74)
internal val ImportKugouColor = Color(0xFF4A82F0)
internal val ImportKuwoColor = Color(0xFFF0A81C)
internal val ImportUncertainColor = Color(0xFFE39A1C)

internal val ImportPanelShape = RoundedCornerShape(28.dp)

internal fun ImportMatchSource.tint(): Color = when (this) {
    ImportMatchSource.NETEASE -> ImportNeteaseColor
    ImportMatchSource.BILIBILI -> ImportBilibiliColor
}

/** 页面顶部的两团柔光，让整页不再是一块平铺的底色；Clean 风格下收得更淡 */
@Composable
internal fun ImportAurora(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val strength = if (NeriDesign.isClean) 0.55f else 1f
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(460.dp)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(colors.primary.copy(alpha = 0.26f * strength), Color.Transparent),
                        center = Offset(size.width * 0.10f, size.height * 0.04f),
                        radius = size.width * 0.90f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(colors.tertiary.copy(alpha = 0.20f * strength), Color.Transparent),
                        center = Offset(size.width * 1.02f, size.height * 0.34f),
                        radius = size.width * 0.72f
                    )
                )
            }
    )
}

/** 面板底色：浅色下是浮在柔光上的白，深色下比背景亮一档，Clean 跟它的底栏、操作坞用同一种底 */
@Composable
internal fun importPanelColor(): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        NeriDesign.isClean -> colors.surfaceContainerHigh.copy(alpha = 0.92f)
        colors.background.luminance() < 0.5f -> colors.surfaceContainer
        else -> colors.surfaceContainerLowest
    }
}

@Composable
internal fun ImportPanel(
    modifier: Modifier = Modifier,
    shape: Shape = ImportPanelShape,
    border: BorderStroke? = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    background: Brush? = null,
    contentPadding: PaddingValues = PaddingValues(20.dp),
    spacing: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(importPanelColor())
            .then(if (background != null) Modifier.background(background) else Modifier)
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content
    )
}

/** 小号胶囊标签，用在格式、分数、状态上 */
@Composable
internal fun ImportPill(
    text: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.13f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = tint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** 封面，右下角可以叠一个来源色点，一眼分清这首来自网易云还是 B 站 */
@Composable
internal fun ImportCover(
    url: String?,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    dimmed: Boolean = false,
    source: ImportMatchSource? = null,
    shape: Shape = NeriDesign.tokens.coverSmallShape
) {
    val colors = MaterialTheme.colorScheme
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                // 先铺一层不透明的底，叠在阴影上时不会透出灰影
                .background(colors.surfaceContainerHigh)
                .background(
                    Brush.linearGradient(
                        listOf(colors.primary.copy(alpha = 0.18f), colors.tertiary.copy(alpha = 0.12f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = colors.primary.copy(alpha = if (dimmed) 0.30f else 0.55f),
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
        if (source != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 4.dp, y = 4.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(colors.background)
                    .padding(2.5.dp)
                    .clip(CircleShape)
                    .background(source.tint())
            )
        }
    }
}

/** 图标加一行说明，用在提示条里 */
@Composable
internal fun ImportIconLine(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = tint,
            modifier = Modifier.weight(1f)
        )
    }
}
