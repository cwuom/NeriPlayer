package moe.ouom.neriplayer.ui.bigscreen.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut

/** 导航栏上的焦点。[selected] 挂在选中的那一栏上 */
@Stable
internal class BigBarFocus {
    val selected = FocusRequester()
    var inside = false

    /** 用户自己刚走到或按下的栏目，页面换过去以后就忘掉 */
    var reached: BigSection? = null
}

/**
 * 停在导航栏上按返回回到第一栏时，焦点跟着选中的栏目走，不然过一会儿又会被原来那一栏选回去
 *
 * 自己用方向键走到的不用管：页面切换要一点时间，这时再去要焦点，会把已经走到下一个的焦点拉回来
 */
@Composable
internal fun rememberBigBarFocus(section: BigSection?): BigBarFocus {
    val focus = remember { BigBarFocus() }
    LaunchedEffect(section) {
        val byUser = focus.reached == section
        focus.reached = null
        if (section != null && focus.inside && !byUser) focus.selected.requestWhenLaidOut()
    }
    return focus
}
