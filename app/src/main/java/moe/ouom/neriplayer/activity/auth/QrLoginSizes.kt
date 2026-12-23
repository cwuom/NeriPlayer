package moe.ouom.neriplayer.activity.auth

import android.view.View
import androidx.core.view.updateLayoutParams
import kotlin.math.roundToInt

internal const val QR_LOGIN_IMAGE_DP = 216

/** 扫码登录页转屏或缩放窗口时不重建，二维码和按钮的大小要跟着窗口重算 */
internal class QrLoginSizes(
    private val card: View,
    private val image: View,
    private val actions: List<View>
) {
    fun fitWindow() {
        val metrics = card.resources.displayMetrics
        fun dp(value: Int): Int = (value * metrics.density).roundToInt()

        val cardSize = minOf(dp(240), metrics.widthPixels - dp(96)).coerceAtLeast(dp(204))
        val imageSize = minOf(dp(QR_LOGIN_IMAGE_DP), cardSize - dp(24)).coerceAtLeast(dp(180))
        val actionWidth = minOf(dp(420), metrics.widthPixels - dp(48)).coerceAtLeast(dp(228))
        card.resizeTo(cardSize)
        image.resizeTo(imageSize)
        actions.forEach { action -> action.updateLayoutParams { width = actionWidth } }
    }

    private fun View.resizeTo(size: Int) = updateLayoutParams {
        width = size
        height = size
    }
}
