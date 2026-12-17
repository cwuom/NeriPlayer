package moe.ouom.neriplayer.ui.screen.tab.settings.about.icon

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import moe.ouom.neriplayer.core.appicon.IconCrop

private const val MAX_ZOOM = 6f

/** 取景框固定不动，拖动和缩放改变的是它对应原图的哪一块，任何时候都不会露出图片以外的区域 */
@Stable
internal class AppIconCropState(private val imageWidth: Int, private val imageHeight: Int) {
    private val largestCrop = minOf(imageWidth, imageHeight).toFloat()

    var crop by mutableStateOf(
        IconCrop(left = (imageWidth - largestCrop) / 2f, top = (imageHeight - largestCrop) / 2f, size = largestCrop)
    )
        private set

    /** [centroid] 是手指中心在取景框里的相对位置，0 到 1，缩放时它下面的画面保持不动 */
    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val size = (crop.size / zoom).coerceIn(largestCrop / MAX_ZOOM, largestCrop)
        val left = crop.left + centroid.x * crop.size - (centroid.x + pan.x) * size
        val top = crop.top + centroid.y * crop.size - (centroid.y + pan.y) * size
        crop = IconCrop(
            left = left.coerceIn(0f, imageWidth - size),
            top = top.coerceIn(0f, imageHeight - size),
            size = size
        )
    }
}
