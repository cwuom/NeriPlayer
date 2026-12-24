package moe.ouom.neriplayer.ui.playback.visual.mod

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.OwnedEffect

/** 同时掉帧时先停最不要紧的：封面效果、排在后面的动效、排在前面的动效，最后才是背景 */
private const val COVER_PATIENCE = 1
private const val LAYER_PATIENCE = 2
private const val BACKGROUND_PATIENCE = LAYER_PATIENCE + ModAppearance.MAX_LAYERS

/**
 * 画布短边的像素上限。雪花、极光这些内容本来就柔和，按屏幕原始分辨率逐像素计算看不出区别，
 * 只会让显卡多干几倍的活；背景更模糊，可以再低一档
 */
private const val LAYER_PIXELS = 900
private const val BACKGROUND_PIXELS = 540

/** 播放页上的模组动效，[slot] 决定在内容的上面还是下面。只是画，不拦截触摸，也不影响无障碍朗读 */
@Composable
internal fun ModPlayerLayers(slot: String) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val visuals = LocalModVisuals.current ?: return
    visuals.appearance.layers.forEachIndexed { index, effect ->
        if (effect.effect.slot == slot) key(effect.key) {
            ModShaderLayer(effect, visuals.watch, LAYER_PATIENCE + ModAppearance.MAX_LAYERS - 1 - index, LAYER_PIXELS)
        }
    }
}

/** 模组自带着色器的背景；返回 false 时由调用方画内置背景 */
@Composable
internal fun modShaderBackdrop(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    val visuals = LocalModVisuals.current ?: return false
    val effect = visuals.appearance.background?.shader ?: return false
    key(effect.key) { ModShaderLayer(effect, visuals.watch, BACKGROUND_PATIENCE, BACKGROUND_PIXELS) }
    return true
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun ModShaderLayer(effect: OwnedEffect, watch: ModEffectWatch, patience: Int, pixels: Int) {
    val shader = rememberModShader(effect, watch, patience) ?: return
    val alpha = effect.effect.alpha.coerceIn(0f, 1f)
    Canvas(Modifier.fillMaxSize().renderWithin { pixels * shader.detail }) {
        shader.prepare(size)
        drawRect(shader.brush, alpha = alpha * shader.opacity)
    }
}

/** 先画在一张较小的画布上再放大到原来的大小。短边本来就不超过上限时直接画，不占额外的显存 */
private fun Modifier.renderWithin(pixels: () -> Float) = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val scale = pixels() / minOf(width, height).coerceAtLeast(1)
    if (scale >= 1f) {
        val placeable = measurable.measure(constraints)
        return@layout layout(width, height) { placeable.place(0, 0) }
    }
    val placeable = measurable.measure(
        Constraints.fixed((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    )
    layout(width, height) {
        placeable.placeWithLayer(0, 0) {
            compositingStrategy = CompositingStrategy.Offscreen
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = width / placeable.width.toFloat()
            scaleY = height / placeable.height.toFloat()
        }
    }
}

/** 封面效果在图层上完成，封面图片本身的加载和缓存不受影响 */
@Composable
internal fun modCoverEffect(): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Modifier
    val visuals = LocalModVisuals.current ?: return Modifier
    val effect = visuals.appearance.cover ?: return Modifier
    val shader = rememberModShader(effect, visuals.watch, COVER_PATIENCE) ?: return Modifier
    return Modifier.graphicsLayer {
        shader.prepare(size)
        renderEffect = shader.renderEffect().asComposeRenderEffect()
        clip = true
    }
}
