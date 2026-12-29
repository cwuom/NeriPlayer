package moe.ouom.neriplayer.ui.effect.glass

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

internal data class AdvancedGlassBackdropFilter(val effect: RenderEffect, val topPx: Int)

/** [cropsAboveRegions] 用于玻璃都在底部的取样层：上面没有玻璃的部分直接显示，不经过滤镜 */
@Stable
internal class AdvancedGlassBackdrop internal constructor(internal val cropsAboveRegions: Boolean = false) {
    internal var positionInWindow: Offset by mutableStateOf(Offset.Unspecified)
    internal var scaleInWindow: Offset by mutableStateOf(Offset(1f, 1f))
    internal var filter: AdvancedGlassBackdropFilter? by mutableStateOf(null)
    internal val renderEffect: RenderEffect? get() = filter?.effect
    internal var localBlurPlan: AdvancedGlassLocalBlurPlan? by mutableStateOf(null)
    internal var freezeLocalBlurFrame: Boolean by mutableStateOf(false)
    /** Read at mask resolution time; positions in window drift apart while the IME pans the window. */
    internal var coordinates: LayoutCoordinates? = null
    private var localBlurRenderer: Any? = null
    private var localBlurRendererCacheKey = NoLocalBlurRendererCacheKey
    private val localBlurHandoffGuards = mutableStateMapOf<Any, Unit>()

    internal val hasActiveBlur: Boolean
        get() = renderEffect != null || localBlurPlan != null

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun localBlurRenderer(cacheKey: Int): AdvancedGlassLocalBlurRenderer {
        val existing = localBlurRenderer as? AdvancedGlassLocalBlurRenderer
        if (existing != null && localBlurRendererCacheKey == cacheKey) return existing
        return AdvancedGlassLocalBlurRenderer().also { renderer ->
            localBlurRenderer = renderer
            localBlurRendererCacheKey = cacheKey
        }
    }

    internal fun invalidateLocalBlurRenderer() {
        localBlurRenderer = null
        localBlurRendererCacheKey = NoLocalBlurRendererCacheKey
        freezeLocalBlurFrame = false
    }

    internal val hasLocalBlurHandoffGuard: Boolean
        get() = localBlurHandoffGuards.isNotEmpty()

    internal fun setLocalBlurHandoffGuard(key: Any, enabled: Boolean) {
        if (enabled) {
            localBlurHandoffGuards[key] = Unit
        } else {
            localBlurHandoffGuards.remove(key)
        }
    }

    internal fun removeLocalBlurHandoffGuard(key: Any) {
        localBlurHandoffGuards -= key
    }
}

@Composable
internal fun rememberAdvancedGlassBackdrop(): AdvancedGlassBackdrop = remember {
    AdvancedGlassBackdrop()
}

internal fun Modifier.captureAdvancedGlassBackdrop(
    backdrop: AdvancedGlassBackdrop
): Modifier = this
    .onGloballyPositioned { coordinates ->
        backdrop.coordinates = coordinates
        backdrop.positionInWindow = coordinates.attachedPositionInWindow()
        backdrop.scaleInWindow = coordinates.advancedGlassScaleInWindow()
    }
    .graphicsLayer {
        val effect = backdrop.filter?.takeIf { it.topPx == 0 }?.effect
        compositingStrategy = resolveAdvancedGlassCompositingStrategy(effect != null)
        renderEffect = effect
    }
    .drawWithCache {
        val filter = backdrop.filter
        val height = size.height.roundToInt()
        if (filter != null && filter.topPx in 1 until height) {
            val source = obtainGraphicsLayer()
            val strip = obtainGraphicsLayer().apply {
                clip = true
                renderEffect = filter.effect
            }
            val top = filter.topPx.toFloat()
            val stripSize = IntSize(size.width.roundToInt(), height - filter.topPx)
            onDrawWithContent {
                // 只录一次页面。上半屏直接显示，下半屏用同一份内容采样玻璃。
                source.record { this@onDrawWithContent.drawContent() }
                clipRect(bottom = top) { drawLayer(source) }
                strip.record(size = stripSize) {
                    translate(top = -top) { drawLayer(source) }
                }
                translate(top = top) { drawLayer(strip) }
            }
        } else {
            onDrawWithContent {
                val plan = backdrop.localBlurPlan
                if (plan == null || Build.VERSION.SDK_INT < ADVANCED_GLASS_BACKEND_MIN_SDK) {
                    drawContent()
                } else {
                    backdrop.localBlurRenderer(plan.rendererCacheKey).render(
                        scope = this,
                        plan = plan,
                        freezeFrame = backdrop.freezeLocalBlurFrame
                    )
                }
            }
        }
    }

internal fun resolveAdvancedGlassCompositingStrategy(
    hasRenderEffect: Boolean
): CompositingStrategy = if (hasRenderEffect) {
    CompositingStrategy.Offscreen
} else {
    CompositingStrategy.Auto
}

private fun LayoutCoordinates.attachedPositionInWindow(): Offset = if (isAttached) {
    positionInWindow()
} else {
    Offset.Unspecified
}

internal fun LayoutCoordinates.advancedGlassScaleInWindow(): Offset {
    if (!isAttached || size.width <= 0 || size.height <= 0) return Offset.Unspecified
    val origin = localToWindow(Offset.Zero)
    val horizontalEnd = localToWindow(Offset(size.width.toFloat(), 0f))
    val verticalEnd = localToWindow(Offset(0f, size.height.toFloat()))
    return Offset(
        x = (horizontalEnd.x - origin.x) / size.width,
        y = (verticalEnd.y - origin.y) / size.height
    )
}

private const val NoLocalBlurRendererCacheKey = Int.MIN_VALUE
