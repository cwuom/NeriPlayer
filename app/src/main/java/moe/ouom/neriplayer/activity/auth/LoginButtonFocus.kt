package moe.ouom.neriplayer.activity.auth

import android.content.res.ColorStateList
import android.graphics.Color
import androidx.annotation.ColorInt
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

private const val FOCUS_OUTLINE_DP = 3

/** 用遥控器或键盘操作时，描边标出停在哪个按钮上 */
internal fun MaterialButton.outlineWhenFocused(@ColorInt color: Int) {
    strokeColor = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(color, Color.TRANSPARENT)
    )
    strokeWidth = (FOCUS_OUTLINE_DP * resources.displayMetrics.density).roundToInt()
}
