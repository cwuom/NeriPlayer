package moe.ouom.neriplayer.common.appicon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File

/** 把当前选择画成各处需要的形式，界面、小组件、通知和快捷方式都从这里取图标 */
object AppIconArtwork {
    /** 自适应图标两层都是 108dp，只有中间 72dp 可见，四周各多出可见边长的四分之一 */
    const val LAYER_BLEED = 0.25f

    private const val SYSTEM_ICON_PX = 192

    @Volatile
    private var systemIcon: Pair<AppIconSelection, Icon>? = null

    fun drawable(
        context: Context,
        selection: AppIconSelection = AppIconStore.current(context)
    ): AdaptiveIconDrawable? {
        val custom = selection.activeCustomImage?.let { customDrawable(context, it) }
        return custom ?: presetDrawable(context, selection.preset)
    }

    fun presetDrawable(context: Context, preset: AppIconPreset): AdaptiveIconDrawable? {
        val resId = preset.launcherIconRes.takeIf { it != 0 } ?: context.applicationInfo.icon
        if (resId == 0) return null
        return (ContextCompat.getDrawable(context, resId)?.mutate() as? AdaptiveIconDrawable)?.also(::smoothLayers)
    }

    fun customDrawable(context: Context, image: File): AdaptiveIconDrawable? {
        val bitmap = BitmapFactory.decodeFile(image.path)
        if (bitmap == null) {
            NPLogger.w("AppIconArtwork", "Custom app icon cannot be decoded: bytes=${image.length()}")
            return null
        }
        return AdaptiveIconDrawable(ColorDrawable(Color.WHITE), BitmapDrawable(context.resources, bitmap))
            .also(::smoothLayers)
    }

    /** 按系统图标形状裁好的位图 */
    fun maskedBitmap(
        context: Context,
        sizePx: Int,
        selection: AppIconSelection = AppIconStore.current(context)
    ): Bitmap? = drawable(context, selection)?.let { icon ->
        createBitmap(sizePx, sizePx).also { bitmap ->
            icon.setBounds(0, 0, sizePx, sizePx)
            icon.draw(Canvas(bitmap))
        }
    }

    /** 铺满正方形的位图，圆角交给使用方，[bleed] 为真时带上自适应图标四周的出血 */
    fun squareBitmap(
        context: Context,
        sizePx: Int,
        bleed: Boolean = false,
        selection: AppIconSelection = AppIconStore.current(context)
    ): Bitmap? = drawable(context, selection)?.let { icon ->
        createBitmap(sizePx, sizePx).also { bitmap ->
            drawLayers(icon, Canvas(bitmap), sizePx, sizePx, if (bleed) 0f else LAYER_BLEED)
        }
    }

    /** 给系统界面展示的图标，通知每次刷新都会取，所以按选择缓存 */
    fun systemIcon(context: Context): Icon {
        val selection = AppIconStore.current(context)
        systemIcon?.takeIf { it.first == selection }?.let { return it.second }
        val bitmap = if (selection.isClassic) null else maskedBitmap(context, SYSTEM_ICON_PX, selection)
        val icon = bitmap?.let(Icon::createWithBitmap)
            ?: Icon.createWithResource(context, context.applicationInfo.icon)
        systemIcon = selection to icon
        return icon
    }

    fun drawLayers(
        icon: AdaptiveIconDrawable,
        canvas: Canvas,
        width: Int,
        height: Int,
        bleed: Float = LAYER_BLEED
    ) {
        val inset = (minOf(width, height) * bleed).toInt()
        listOfNotNull<Drawable>(icon.background, icon.foreground).forEach { layer ->
            layer.setBounds(-inset, -inset, width + inset, height + inset)
            layer.draw(canvas)
        }
    }

    // 位图图层分辨率高，开 mipmap 让缩小后边缘不发糊
    private fun smoothLayers(icon: AdaptiveIconDrawable) {
        (icon.foreground as? BitmapDrawable)?.apply {
            setMipMap(true)
            isFilterBitmap = true
        }
    }
}
