package moe.ouom.neriplayer.ui.component.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.focusProperties

fun Modifier.blockUnderlyingTouches(): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    // 整页大小的一块，不能让遥控器或键盘的焦点停在它上面
    focusProperties { canFocus = false }.clickable(
        interactionSource = interactionSource,
        indication = null,
        onClick = {}
    )
}
