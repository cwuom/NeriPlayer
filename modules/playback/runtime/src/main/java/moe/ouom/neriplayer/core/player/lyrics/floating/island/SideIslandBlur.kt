package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import moe.ouom.neriplayer.common.logging.logFallback
import java.lang.reflect.Method
import kotlin.math.roundToInt

private const val TAG = "SideIslandBlur"

/** 公开的模糊接口按整个窗口生效，跟不上小岛变化的形状，所以借用系统给窗口背景用的模糊图层 */
internal class SideIslandBlur private constructor(
    private val layer: Drawable,
    private val setCornerRadius: Method
) {
    private var appliedRadius = -1f

    fun draw(canvas: Canvas, body: RectF, radius: Float, alpha: Float) {
        if (!canvas.isHardwareAccelerated) return
        if (appliedRadius != radius) {
            setCornerRadius.invoke(layer, radius)
            appliedRadius = radius
        }
        layer.alpha = (alpha * 255f).roundToInt()
        layer.setBounds(body.left.roundToInt(), body.top.roundToInt(), body.right.roundToInt(), body.bottom.roundToInt())
        layer.draw(canvas)
    }

    companion object {
        fun create(view: View, blurRadiusPx: Int): SideIslandBlur? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
            val root = view.parent ?: return null
            return runCatching {
                val layer = root.javaClass.getMethod("createBackgroundBlurDrawable").invoke(root) as Drawable
                val type = layer.javaClass
                type.getMethod("setBlurRadius", Int::class.javaPrimitiveType).invoke(layer, blurRadiusPx)
                layer.callback = view
                SideIslandBlur(layer, type.getMethod("setCornerRadius", Float::class.javaPrimitiveType))
            }.logFallback(TAG) { "window blur is unavailable, using the solid island" }.getOrNull()
        }
    }
}
