package moe.ouom.neriplayer.ui.pictures

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAndroidRectF
import androidx.core.graphics.createBitmap
import java.io.File
import java.io.IOException

/**
 * 把测试里排好版的页面存成图片。CI 会和主线上一次的图片比较，把有变化的页面列给审查的人看，不会因此失败。
 * 对比脚本是 .github/scripts/page_pictures.py。
 */
internal object PagePictures {
    private val folder = File("build/outputs/page-pictures")
    private val covered = Paint().apply { color = Color.GRAY }

    /** 图片只给人看，写不进磁盘时不能让测试失败；页面画不出来仍然算失败 */
    fun save(name: String, view: View, changing: List<Rect> = emptyList(), into: File = folder) {
        val whole = createBitmap(view.width, view.height)
        val canvas = Canvas(whole)
        view.draw(canvas)
        // 日期这类每天都变的地方盖成灰块，不然没改界面也会报有变化
        changing.forEach { canvas.drawRect(it.toAndroidRectF(), covered) }
        val page = Bitmap.createBitmap(whole, 0, 0, whole.width, contentHeight(whole))
        val file = File(into, "$name.png")
        if (!write(page, file)) {
            // 只写了一半的图片会被当成页面变了
            file.delete()
            println("Could not write the page picture $file")
        }
    }

    private fun write(picture: Bitmap, file: File): Boolean = try {
        file.parentFile?.mkdirs()
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    } catch (_: IOException) {
        false
    }

    /** 窗口比内容高得多，去掉下面和最后一行一模一样的空白 */
    private fun contentHeight(picture: Bitmap): Int {
        val row = IntArray(picture.width)
        val blank = picture.rowAt(picture.height - 1, IntArray(picture.width))
        val last = (picture.height - 1 downTo 0).firstOrNull { !picture.rowAt(it, row).contentEquals(blank) } ?: 0
        return (last + 1 + BOTTOM_MARGIN).coerceAtMost(picture.height)
    }

    private fun Bitmap.rowAt(y: Int, into: IntArray): IntArray = into.also { getPixels(it, 0, width, 0, y, width, 1) }

    private const val BOTTOM_MARGIN = 24
}
