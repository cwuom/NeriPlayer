package moe.ouom.neriplayer.ui.tv.player

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import kotlin.coroutines.coroutineContext
import kotlin.math.sin
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.animation.isNewAmbientFrameSlot
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.playback.visual.nowPlayingBlurImageRequest
import moe.ouom.neriplayer.ui.tv.component.tvAmbienceSupported

private const val BackdropBlur = 20f
private const val BackdropSizePx = 96
private const val BackdropFadeMillis = 900
private const val CoverSearchMillis = 800L
private const val DriftFrameNanos = 1_000_000_000L / 30L
private const val NanosPerSecond = 1_000_000_000f

/** 放大到把封面四边裁掉：很多封面带白边，露在屏幕边上会像没铺满 */
private const val BackdropScale = 1.55f

private val Scrim = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.34f), 0.45f to Color.Black.copy(alpha = 0.3f), 1f to Color.Black.copy(alpha = 0.56f)
)

/** 颜色提艳再压暗，白字放在上面才清楚 */
private val BackdropTone = ColorFilter.colorMatrix(
    ColorMatrix().apply {
        setToSaturation(1.55f)
        for (row in 0..2) for (column in 0..2) this[row, column] *= 0.66f
    }
)

/** 封面揉成一片颜色铺满屏幕，放歌时很慢地流动，长时间开着也不会把电视烧出印子 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun TvPlayerBackdrop(coverUrl: String?, playing: Boolean) {
    val context = LocalContext.current
    val offline = LocalBigScreen.current.offlineMode
    // 换歌时新旧两张同时在屏幕上，谁先读完不一定，各记各的
    val painted = remember { mutableStateSetOf<String>() }
    val turns = rememberCoverTurns(coverUrl)
    LaunchedEffect(turns.currentState, turns.targetState) { painted.retainAll { it == turns.currentState || it == turns.targetState } }
    val visible = turns.currentState in painted || turns.targetState in painted
    val drift = rememberDrift(playing && visible && remember(context) { tvAmbienceSupported(context) })
    Box(Modifier.fillMaxSize().clipToBounds().background(MaterialTheme.colorScheme.background)) {
        turns.Crossfade(animationSpec = tween(BackdropFadeMillis)) { url ->
            if (url != null) AsyncImage(
                model = remember(url, offline) {
                    // 小图放大到整个屏幕，色阶少了会看到一圈圈的纹路
                    nowPlayingBlurImageRequest(context, url, BackdropBlur, BackdropSizePx, assetVersion = "tv-player", offlineMode = offline)
                        .bitmapConfig(Bitmap.Config.ARGB_8888).build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = { painted += url },
                onError = { painted -= url },
                colorFilter = BackdropTone,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val time = drift.value
                    scaleX = BackdropScale + 0.07f * sin(time / 13f)
                    scaleY = scaleX
                    rotationZ = 6f * sin(time / 17f)
                    translationX = size.width * 0.07f * sin(time / 11f)
                    translationY = size.height * 0.07f * sin(time / 19f)
                }
            )
        }
        Box(Modifier.fillMaxSize().background(Scrim))
    }
}

/** 一次只换一张：连着切歌时等这一张换完，直接到最后那一首，大图不会越叠越多。封面还在找的时候先留着上一张，免得黑一下 */
@Composable
private fun rememberCoverTurns(url: String?): Transition<String?> {
    var shown by remember { mutableStateOf(url) }
    val turns = updateTransition(shown, label = "tv_player_backdrop")
    LaunchedEffect(url, turns.isRunning) {
        if (turns.isRunning) return@LaunchedEffect
        if (url == null) delay(CoverSearchMillis)
        shown = url
    }
    return turns
}

/** 流动到第几秒。系统关掉动画时不动，暂停时停在原处 */
@Composable
private fun rememberDrift(moving: Boolean): State<Float> {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        if (!moving || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        var last = 0L
        while (true) withInfiniteAnimationFrameNanos { now ->
            if (!isNewAmbientFrameSlot(last, now, DriftFrameNanos)) return@withInfiniteAnimationFrameNanos
            if (last != 0L) time.floatValue += (now - last) / NanosPerSecond
            last = now
        }
    }
    return time
}
