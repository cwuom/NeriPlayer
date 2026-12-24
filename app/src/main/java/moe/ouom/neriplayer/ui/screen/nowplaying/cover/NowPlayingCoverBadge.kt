package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.graphics.scale
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceBadge
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceType
import moe.ouom.neriplayer.ui.animation.LocalSharedCoverFlight
import moe.ouom.neriplayer.ui.animation.SharedCoverFlightState

@Composable
internal fun NowPlayingCoverSourceBadge(
    show: Boolean,
    animate: Boolean,
    sourceType: PlaybackSourceType?,
    modifier: Modifier,
    coverFlight: NowPlayingLyricsCoverFlight? = null
) {
    val binding = NowPlayingCoverBadgeDrawingBinding(LocalSharedCoverFlight.current, coverFlight)
    val unobscured by rememberNowPlayingCoverBadgeUnobscured(binding)
    val visibleSource = sourceType.takeIf { show && unobscured }
    val scale = rememberNowPlayingCoverBadgeScale(animate, visibleSource)
    NowPlayingCoverVisibleBadge(visibleSource, scale, modifier)
}

private data class NowPlayingCoverBadgeDrawingBinding(
    val parentFlight: SharedCoverFlightState?,
    val coverFlight: NowPlayingLyricsCoverFlight?
) {
    val unobscured: Boolean
        get() {
            val parent = parentFlight
            val child = coverFlight
            if (parent != null && (parent.linked || parent.hidesCovers)) return false
            return child == null || !child.hidesEndpoints
        }
}

@Composable
private fun rememberNowPlayingCoverBadgeUnobscured(
    binding: NowPlayingCoverBadgeDrawingBinding
): State<Boolean> = remember(binding) {
    derivedStateOf(structuralEqualityPolicy()) { binding.unobscured }
}

@Composable
private fun rememberNowPlayingCoverBadgeScale(
    animate: Boolean,
    sourceType: PlaybackSourceType?
): State<Float> {
    val input = NowPlayingCoverBadgeEntryInput(animate, sourceType)
    val enterReady = rememberNowPlayingCoverBadgeEnterReady(input)
    return animateFloatAsState(
        targetValue = nowPlayingCoverBadgeScaleTarget(enterReady, sourceType),
        animationSpec = nowPlayingCoverBadgeAnimationSpec(animate && enterReady),
        label = "cover_source_badge_scale"
    )
}

private data class NowPlayingCoverBadgeEntryInput(
    val animate: Boolean,
    val sourceType: PlaybackSourceType?
)

@Stable
private class NowPlayingCoverBadgeEntryOwner {
    private var input: NowPlayingCoverBadgeEntryInput? = null
    var enterReady by mutableStateOf(false)
        private set

    fun updateInput(next: NowPlayingCoverBadgeEntryInput) {
        if (input == next) return
        input = next
        enterReady = !next.animate
    }

    suspend fun awaitEntry(expected: NowPlayingCoverBadgeEntryInput) {
        if (!expected.animate || expected.sourceType == null) return
        // 等真实封面接回绘制后再开始，避免入场动画在父转场里提前播完
        withFrameNanos { }
        if (input == expected) enterReady = true
    }
}

@Composable
private fun rememberNowPlayingCoverBadgeEnterReady(
    input: NowPlayingCoverBadgeEntryInput
): Boolean {
    val owner = remember { NowPlayingCoverBadgeEntryOwner() }
    owner.updateInput(input)
    LaunchedEffect(input) { owner.awaitEntry(input) }
    return owner.enterReady
}

internal fun nowPlayingCoverBadgeScaleTarget(show: Boolean, sourceType: PlaybackSourceType?): Float =
    if (show && sourceType != null) 1f else 0f

private fun nowPlayingCoverBadgeAnimationSpec(animate: Boolean): AnimationSpec<Float> =
    if (animate) tween(durationMillis = 520, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))
    else snap()

@Composable
private fun NowPlayingCoverVisibleBadge(
    sourceType: PlaybackSourceType?,
    scale: State<Float>,
    modifier: Modifier
) {
    sourceType?.let { source -> NowPlayingCoverBadgeImage(source, scale, modifier) }
}

@Composable
private fun NowPlayingCoverBadgeImage(
    source: PlaybackSourceType,
    scale: State<Float>,
    modifier: Modifier
) {
    PlaybackSourceBadge(
        source = source,
        modName = nowPlayingModName(source),
        modIcon = nowPlayingModIcon(source),
        modifier = modifier.graphicsLayer {
            val value = scale.value
            transformOrigin = TransformOrigin.Center
            scaleX = value
            scaleY = value
            alpha = value
        }
    )
}
