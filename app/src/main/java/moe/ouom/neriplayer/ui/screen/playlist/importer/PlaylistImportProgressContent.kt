package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportProgress

/** 读取歌单链接，没有逐条结果可看，用进度环表示 */
@Composable
internal fun PlaylistImportProgressContent(
    title: String,
    progress: PlaylistImportProgress,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            // 横屏手机高度不够时能滚动，取消按钮不会被挤没
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp)
            .padding(bottom = LocalMiniPlayerHeight.current + 56.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            ImportProgressRing(fraction = progress.fraction, modifier = Modifier.size(148.dp))
            RollingText(
                text = stringResource(AppR.string.playlist_import_count_progress, progress.done, progress.total),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
            )
        }
        Spacer(Modifier.height(28.dp))
        Text(text = title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        ImportButton(
            text = stringResource(AppR.string.playlist_import_cancel),
            onClick = onCancel,
            tone = ImportButtonTone.NEUTRAL
        )
    }
}

/** 单个链接可能要等几秒，弧线一直缓慢转动，表示没有卡住 */
@Composable
private fun ImportProgressRing(fraction: Float, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val sweep by animateFloatAsState(
        targetValue = 360f * fraction.coerceAtLeast(0.12f),
        animationSpec = NeriMotion.smooth(),
        label = "playlist-import-ring-sweep"
    )
    val transition = rememberInfiniteTransition(label = "playlist-import-ring")
    val rotation by transition.animateFloat(
        initialValue = -90f,
        targetValue = 270f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "playlist-import-ring-rotation"
    )
    Canvas(modifier = modifier) {
        val width = 8.dp.toPx()
        val arcSize = Size(size.width - width, size.height - width)
        val topLeft = Offset(width / 2f, width / 2f)
        val stroke = Stroke(width, cap = StrokeCap.Round)
        drawArc(colors.onSurface.copy(alpha = 0.07f), 0f, 360f, false, topLeft, arcSize, style = stroke)
        drawArc(colors.primary, rotation, sweep, false, topLeft, arcSize, style = stroke)
    }
}
