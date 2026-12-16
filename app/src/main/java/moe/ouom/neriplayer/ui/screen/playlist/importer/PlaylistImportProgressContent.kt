package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportProgress

/** 读取链接、写入歌单这两段没有逐条结果可看，用一圈渐变的进度环表示 */
@Composable
internal fun PlaylistImportProgressContent(
    title: String,
    progress: PlaylistImportProgress,
    onCancel: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val fraction by animateFloatAsState(progress.fraction, label = "playlist-import-ring")
    Column(
        modifier = modifier
            .fillMaxSize()
            // 横屏手机的高度放不下进度环加按钮，放不下时能滚，取消按钮不会被挤没
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(top = 16.dp, bottom = LocalMiniPlayerHeight.current + 56.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            ImportProgressRing(fraction = fraction, modifier = Modifier.size(196.dp))
            Text(
                text = emphasizeDigits(
                    "${(fraction * 100).toInt()}%",
                    SpanStyle(fontSize = 52.sp, letterSpacing = (-1.5).sp)
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface
            )
        }
        Spacer(Modifier.height(36.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(AppR.string.playlist_import_count_progress, progress.done, progress.total),
            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
            color = colors.onSurfaceVariant
        )
        Spacer(Modifier.height(28.dp))
        // 已经开始写入歌单时没有取消可言，按钮收起来，位置留着不让上面的内容跳动
        Box(modifier = Modifier.height(44.dp), contentAlignment = Alignment.Center) {
            if (onCancel != null) {
                ImportSoftButton(
                    text = stringResource(AppR.string.playlist_import_cancel),
                    onClick = onCancel,
                    tint = colors.onSurface
                )
            }
        }
    }
}

@Composable
private fun ImportProgressRing(fraction: Float, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "playlist-import-ring-halo")
    val halo by transition.animateFloat(
        initialValue = 0.82f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Reverse),
        label = "playlist-import-ring-halo-scale"
    )
    val track = colors.onSurface.copy(alpha = 0.07f)
    val primary = colors.primary
    val tertiary = colors.tertiary
    Canvas(modifier = modifier) {
        // 环后面一团缓慢呼吸的光
        drawCircle(
            brush = Brush.radialGradient(listOf(primary.copy(alpha = 0.20f), Color.Transparent)),
            radius = size.minDimension / 2f * halo
        )
        val strokeWidth = 12.dp.toPx()
        val inset = strokeWidth / 2f + 14.dp.toPx()
        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
        drawArc(track, 0f, 360f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        if (fraction > 0f) {
            rotate(-90f) {
                drawArc(
                    brush = Brush.sweepGradient(listOf(primary, tertiary, primary)),
                    startAngle = 0f,
                    sweepAngle = 360f * fraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = stroke
                )
            }
        }
    }
}
