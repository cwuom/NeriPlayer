package moe.ouom.neriplayer.core.player.service.lyrics

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import androidx.core.graphics.get
import androidx.core.graphics.scale

/** 大卡头像与分享图同尺寸，共用一张位图；系统里它们都按几十 dp 显示，不需要 480px 原图 */
internal const val SUPER_ISLAND_AVATAR_SIZE_PX = 224
internal const val SUPER_ISLAND_ISLAND_SIZE_PX = 120
internal const val SUPER_ISLAND_SMALL_ISLAND_SIZE_PX = 88
private const val AVERAGE_COLOR_SAMPLE_SIZE_PX = 24

/**
 * 超级岛每次渲染都要把封面随通知跨 Binder 送出，缩放和取色在后台线程一次做完，
 * 主线程只复用结果。
 */
internal class XiaomiSuperIslandArtwork(
    val avatarBitmap: Bitmap,
    val islandBitmap: Bitmap,
    val smallIslandBitmap: Bitmap,
    val averageColor: Int,
) {
    val avatar: Icon = Icon.createWithBitmap(avatarBitmap)
    val share: Icon = Icon.createWithBitmap(avatarBitmap)
    val island: Icon = Icon.createWithBitmap(islandBitmap)
    val smallIsland: Icon = Icon.createWithBitmap(smallIslandBitmap)

    val byteCount: Int
        get() = avatarBitmap.allocationByteCount +
            islandBitmap.allocationByteCount +
            smallIslandBitmap.allocationByteCount
}

internal fun buildXiaomiSuperIslandArtwork(source: Bitmap, defaultColor: Int): XiaomiSuperIslandArtwork =
    XiaomiSuperIslandArtwork(
        avatarBitmap = scaleSquare(source, SUPER_ISLAND_AVATAR_SIZE_PX),
        islandBitmap = scaleSquare(source, SUPER_ISLAND_ISLAND_SIZE_PX),
        smallIslandBitmap = scaleSquare(source, SUPER_ISLAND_SMALL_ISLAND_SIZE_PX),
        averageColor = averageColor(source, defaultColor),
    )

private fun scaleSquare(source: Bitmap, targetSize: Int): Bitmap {
    if (source.width == targetSize && source.height == targetSize) return source
    return source.scale(targetSize, targetSize)
}

private fun averageColor(bitmap: Bitmap, defaultColor: Int): Int {
    val sample = scaleSquare(bitmap, AVERAGE_COLOR_SAMPLE_SIZE_PX)
    var red = 0L
    var green = 0L
    var blue = 0L
    var count = 0L
    for (y in 0 until sample.height) {
        for (x in 0 until sample.width) {
            val color = sample[x, y]
            red += Color.red(color)
            green += Color.green(color)
            blue += Color.blue(color)
            count++
        }
    }
    if (count == 0L) return defaultColor
    return Color.rgb(
        (red / count).toInt(),
        (green / count).toInt(),
        (blue / count).toInt()
    ) or (0xFF shl 24)
}
