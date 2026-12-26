package moe.ouom.neriplayer.ui.pictures

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.core.graphics.createBitmap
import java.io.File

/**
 * 把测试里排好版的页面存成图片。CI 会和主线上一次的图片比较，把有变化的页面列给审查的人看，不会因此失败。
 * 对比脚本是 .github/scripts/page_pictures.py。
 */
internal object PagePictures {
    private val folder = File("build/outputs/page-pictures")

    fun save(name: String, view: View) {
        val whole = createBitmap(view.width, view.height)
        view.draw(Canvas(whole))
        val page = Bitmap.createBitmap(whole, 0, 0, whole.width, contentHeight(whole))
        folder.mkdirs()
        val written = File(folder, "$name.png").outputStream().use { page.compress(Bitmap.CompressFormat.PNG, 100, it) }
        check(written) { "Could not write the picture of $name" }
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
