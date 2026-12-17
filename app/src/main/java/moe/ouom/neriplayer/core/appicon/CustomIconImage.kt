package moe.ouom.neriplayer.core.appicon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import androidx.core.graphics.createBitmap
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.appicon.AppIconArtwork

/** 原图上的一块正方形区域，单位是原图像素 */
internal data class IconCrop(val left: Float, val top: Float, val size: Float)

/** 把用户选的图片读进来，再按裁剪区域写成自适应图标的前景 */
internal object CustomIconImage {
    private const val MAX_SOURCE_PX = 2048
    private const val VISIBLE_PX = 512
    private const val JPEG_QUALITY = 92

    /** 按拍摄方向摆正，并限制长边，避免相机原图占满内存 */
    @Throws(IOException::class)
    fun decode(context: Context, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = MAX_SOURCE_PX.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1f) {
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1)
                )
            }
        }

    @Throws(IOException::class)
    fun write(source: Bitmap, crop: IconCrop, target: File) {
        val rendered = render(source, crop)
        val written = target.outputStream().use { rendered.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        rendered.recycle()
        if (!written) throw IOException("Cannot encode custom app icon")
    }

    /** 裁剪区域落在中间的可见部分，四周的出血用它自己镜像补齐，不把框外的画面带出去 */
    fun render(source: Bitmap, crop: IconCrop): Bitmap {
        val visible = renderVisible(source, crop)
        val inset = VISIBLE_PX * AppIconArtwork.LAYER_BLEED
        val side = (VISIBLE_PX + inset * 2).roundToInt()
        val mirrored = BitmapShader(visible, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR).apply {
            setLocalMatrix(Matrix().apply { setTranslate(inset, inset) })
        }
        val output = createBitmap(side, side)
        Canvas(output).drawPaint(Paint().apply { shader = mirrored })
        visible.recycle()
        return output
    }

    private fun renderVisible(source: Bitmap, crop: IconCrop): Bitmap {
        val scale = VISIBLE_PX / crop.size
        source.setHasMipMap(true)
        return createBitmap(VISIBLE_PX, VISIBLE_PX).also { output ->
            // 裁剪框的边缘可能差不到一个像素，延伸边缘避免露出底色
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(
                    Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(-crop.left * scale, -crop.top * scale)
                    }
                )
            }
            // JPEG 没有透明度，透明底的图片垫白
            Canvas(output).apply {
                drawColor(Color.WHITE)
                drawPaint(Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
            }
        }
    }
}
