package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.focus.keyScrollPastEnds
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut

/** 面板里再往里走一步，返回时回到刚才按的那一行 */
@Stable
internal class BigSteps {
    var current by mutableStateOf<(@Composable () -> Unit)?>(null)
        private set
    private var from by mutableStateOf<String?>(null)
    private val requester = FocusRequester()

    /** 走过一步再回来的，从左边进来 */
    val returning: Boolean get() = from != null

    /** 从标着 [row] 的那一行进去 */
    fun open(row: String, step: @Composable () -> Unit) {
        from = row
        current = step
    }

    fun back() {
        current = null
    }

    /** 能往里走的那几行都要标上 */
    fun mark(row: String): Modifier = if (row == from) Modifier.focusRequester(requester) else Modifier

    suspend fun returnFocus() {
        if (returning) requester.requestWhenLaidOut()
    }
}

@Composable
internal fun BigStepped(steps: BigSteps, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val step = steps.current
    BigBackHandler(enabled = step != null, onBack = steps::back)
    if (step != null) return Box(Modifier.bigAppear(fromX = StepShift)) { step() }
    LaunchedEffect(steps) { steps.returnFocus() }
    Column(
        modifier = (if (steps.returning) Modifier.bigAppear(fromX = -StepShift) else Modifier).keyScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content
    )
}

private val StepShift = 28.dp

/** 说明文字上停不了焦点，走到头了再按方向键就翻页面，后面的字才看得到 */
@Composable
internal fun Modifier.keyScroll(state: ScrollState): Modifier = keyScrollPastEnds(state).verticalScroll(state)
