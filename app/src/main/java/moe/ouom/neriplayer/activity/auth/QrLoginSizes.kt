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

        // 页面左右各留 24dp，小窗再窄也不能超出这个宽度，否则两边会被裁掉
        val available = metrics.widthPixels - dp(48)
        val cardSize = minOf(dp(240), metrics.widthPixels - dp(96)).coerceAtLeast(dp(204)).coerceAtMost(available)
        val imageSize = minOf(dp(QR_LOGIN_IMAGE_DP), cardSize - dp(24)).coerceAtLeast(dp(180)).coerceAtMost(cardSize)
        val actionWidth = minOf(dp(420), available)
        card.resizeTo(cardSize)
        image.resizeTo(imageSize)
        actions.forEach { action -> action.updateLayoutParams { width = actionWidth } }
    }

    private fun View.resizeTo(size: Int) = updateLayoutParams {
        width = size
        height = size
    }
}
