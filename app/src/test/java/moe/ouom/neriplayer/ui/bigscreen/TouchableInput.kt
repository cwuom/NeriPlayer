package moe.ouom.neriplayer.ui.bigscreen

import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager

/** 测试环境切不进系统的触摸模式，由 [touched] 代替 */
internal class TouchableInput(private val system: InputModeManager, private val touched: () -> Boolean) : InputModeManager {
    override val inputMode: InputMode get() = if (touched()) InputMode.Touch else system.inputMode

    override fun requestInputMode(inputMode: InputMode): Boolean = system.requestInputMode(inputMode)
}
