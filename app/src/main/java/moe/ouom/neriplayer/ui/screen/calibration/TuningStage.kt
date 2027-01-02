package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningSound
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 声音像浪一样起伏，一次约 2.7 秒，画面跟着一起呼吸 */
private const val SWELL_SECONDS = 131_072 / 48_000.0
private const val CORNERS = 96
private const val TURN = 2 * PI

/** 凭耳朵微调时的画面：一团会呼吸的颜色，换一种声音就换一种颜色 */
@Composable
internal fun TuningStage(playing: TuningSound, modifier: Modifier = Modifier) {
    // 声音用的是哪种颜色，不能暗示哪个更好
    val (shade, onShade) = with(MaterialTheme.colorScheme) {
        when (playing) {
            TuningSound.ORIGINAL -> secondaryContainer to onSecondaryContainer
            TuningSound.FIRST -> primary to onPrimary
            TuningSound.SECOND -> tertiary to onTertiary
        }
    }
    val colour by animateColorAsState(shade, tween(420), label = "tuning-colour")
    val seconds = remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(Unit) {
        val begun = withInfiniteAnimationFrameNanos { it }
        while (true) withInfiniteAnimationFrameNanos { seconds.doubleValue = (it - begun) / 1e9 }
    }
    val ripple = remember { Animatable(1f) }
    var before by remember { mutableStateOf(playing) }
    LaunchedEffect(playing) {
        if (playing == before) return@LaunchedEffect
        before = playing
        ripple.snapTo(0f)
        ripple.animateTo(1f, tween(900, easing = NeriMotion.SmoothInOut))
    }
    val path = remember { Path() }
    Box(modifier.clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val now = seconds.doubleValue
            val swell = (1 - cos(now / SWELL_SECONDS * TURN)).toFloat() / 2
            val radius = size.minDimension * lerp(0.21f, 0.235f, swell)
            val out = ripple.value
            if (out < 1f) drawCircle(colour.copy(alpha = 0.5f * (1 - out)), radius * lerp(1f, 2.1f, out), style = Stroke(lerp(5f, 1f, out).dp.toPx()))
            blob(path, radius * lerp(1.42f, 1.7f, swell), now * 0.7 + 2)
            drawPath(path, colour.copy(alpha = 0.14f))
            blob(path, radius * lerp(1.2f, 1.34f, swell), -now * 0.9 + 1)
            drawPath(path, colour.copy(alpha = 0.26f))
            blob(path, radius, now)
            drawPath(path, colour)
        }
        AnimatedContent(
            playing, transitionSpec = { (fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.8f)) togetherWith fadeOut(tween(110)) }, label = "tuning-letter"
        ) { Text(soundName(it), color = onShade, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.headlineMedium) }
    }
}

/** 一团不太圆的圆，边上慢慢地动 */
private fun DrawScope.blob(path: Path, radius: Float, phase: Double) {
    path.reset()
    for (corner in 0 until CORNERS) {
        val angle = corner * TURN / CORNERS
        val far = radius * (1 + 0.045 * sin(3 * angle + phase) + 0.03 * sin(5 * angle - phase * 0.8 + 1)).toFloat()
        val (x, y) = center.x + far * cos(angle).toFloat() to center.y + far * sin(angle).toFloat()
        if (corner == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
}

@Composable
internal fun soundName(sound: TuningSound): String = when (sound) {
    TuningSound.ORIGINAL -> stringResource(CoreCommonR.string.calibration_tune_original)
    TuningSound.FIRST -> "A"
    TuningSound.SECOND -> "B"
}
