package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.ImportPreviewState

private enum class PreviewPhase { IDLE, LOADING, PLAYING }

/** 可以试听的封面：平时一个小播放键，试听时变成进度环和跳动的音柱 */
@Composable
internal fun ImportPreviewCover(
    url: String?,
    /** 正在试听的不是这首时为 null */
    preview: ImportPreviewState?,
    onToggle: (() -> Unit)?,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    dimmed: Boolean = false,
    /** 右下角的来源色点，颜色与比例条一致 */
    source: ImportMatchSource? = null
) {
    if (onToggle == null) {
        ImportCover(url = url, modifier = modifier, size = size, dimmed = dimmed)
        return
    }
    val context = LocalContext.current
    val phase = when {
        preview == null -> PreviewPhase.IDLE
        preview.playing -> PreviewPhase.PLAYING
        else -> PreviewPhase.LOADING
    }
    val label = stringResource(
        if (preview == null) AppR.string.playlist_import_preview else AppR.string.playlist_import_preview_stop
    )
    val scrim by animateFloatAsState(if (preview == null) 0f else 0.52f, label = "playlist-import-preview-scrim")
    Box(modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(NeriDesign.tokens.coverSmallShape)
                .clickable(onClickLabel = label, role = Role.Button) {
                    context.performHapticFeedback(HapticFeedbackEffect.Click)
                    onToggle()
                }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center
        ) {
            ImportCover(url = url, size = size, dimmed = dimmed)
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = scrim }.background(Color.Black))
            AnimatedContent(
                targetState = phase,
                transitionSpec = {
                    (fadeIn(tween(160)) + scaleIn(NeriMotion.snappy(), initialScale = 0.7f))
                        .togetherWith(fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.8f))
                },
                contentAlignment = Alignment.Center,
                label = "playlist-import-preview-phase"
            ) { shown ->
                when (shown) {
                    PreviewPhase.IDLE -> PreviewPlayBadge()
                    PreviewPhase.LOADING -> CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        color = Color.White,
                        strokeWidth = 2.dp
                    )
                    PreviewPhase.PLAYING -> PreviewPlaying(fraction = preview?.fraction ?: 0f)
                }
            }
        }
        if (source != null) SourceDot(source.tint(), Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun SourceDot(tint: Color, modifier: Modifier) {
    Box(
        modifier = modifier
            .offset(x = 4.dp, y = 4.dp)
            .size(15.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.background)
            .padding(2.5.dp)
            .clip(CircleShape)
            .background(tint)
    )
}

@Composable
private fun PreviewPlayBadge() {
    Box(
        modifier = Modifier.size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.42f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(17.dp)
        )
    }
}

@Composable
private fun PreviewPlaying(fraction: Float) {
    val progress by animateFloatAsState(fraction, tween(140, easing = LinearEasing), label = "playlist-import-preview-ring")
    val transition = rememberInfiniteTransition(label = "playlist-import-preview-bars")
    val bars = listOf(460, 620, 390).map { duration ->
        transition.animateFloat(
            initialValue = 0.3f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(duration, easing = NeriMotion.SmoothInOut), RepeatMode.Reverse),
            label = "playlist-import-preview-bar"
        )
    }
    Canvas(Modifier.size(36.dp)) {
        val ring = 2.dp.toPx()
        val arcSize = Size(size.width - ring, size.height - ring)
        val topLeft = Offset(ring / 2f, ring / 2f)
        drawArc(Color.White.copy(alpha = 0.28f), 0f, 360f, false, topLeft, arcSize, style = Stroke(ring))
        drawArc(
            color = Color.White,
            startAngle = -90f,
            sweepAngle = 360f * progress,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(ring, cap = StrokeCap.Round)
        )
        val step = 5.dp.toPx()
        val full = 12.dp.toPx()
        bars.forEachIndexed { index, level ->
            val x = center.x + (index - 1) * step
            val half = full * level.value / 2f
            drawLine(Color.White, Offset(x, center.y - half), Offset(x, center.y + half), 2.5.dp.toPx(), StrokeCap.Round)
        }
    }
}
