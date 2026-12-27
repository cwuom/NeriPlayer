package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import moe.ouom.neriplayer.ui.bigscreen.shell.BigFocusMemory
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut

/** 当前页面的焦点记录；浮层里的控件不参与，所以默认没有 */
internal val LocalBigFocusMemory = compositionLocalOf<BigFocusMemory?> { null }

/**
 * 这一层里最后拿到焦点的控件；被盖住再露出来时直接回到它
 *
 * 浮层消失的那一刻系统会先把焦点随便放到一个控件上，所以盖住期间的记录不更新
 */
internal class BigFocusTrail(private val outer: BigFocusTrail?) {
    private var last: FocusRequester? = null

    /** 原来那一项已经没了就去这里，比如刚刚卸载的那一行。不管的话会退到整层的第一项，也就是导航栏 */
    private var spare: FocusRequester? = null
    private var held = false

    fun onFocused(requester: FocusRequester) {
        if (held) return
        last = requester
        outer?.onFocused(requester)
    }

    fun hold() {
        held = true
    }

    fun holdSpare(requester: FocusRequester) {
        spare = requester
        outer?.holdSpare(requester)
    }

    fun dropSpare(requester: FocusRequester) {
        if (spare === requester) spare = null
        outer?.dropSpare(requester)
    }

    /** 那一项还在就把焦点还给它 */
    suspend fun returnFocus(): Boolean = try {
        last?.requestWhenLaidOut() == true || spare?.requestWhenLaidOut() == true
    } finally {
        held = false
    }
}

internal val LocalBigFocusTrail = compositionLocalOf<BigFocusTrail?> { null }

/** 记住焦点停在这一项；关掉浮层或从下一级页面返回时，焦点回到这里 */
@Composable
internal fun Modifier.bigFocusKey(key: String?): Modifier {
    val memory = LocalBigFocusMemory.current
    val trail = LocalBigFocusTrail.current
    val sounds = LocalBigKeySounds.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(memory, key) {
        if (key != null && memory?.restores(key) == true) requester.requestWhenLaidOut()
    }
    return focusRequester(requester).onFocusChanged {
        if (!it.isFocused) return@onFocusChanged
        trail?.onFocused(requester)
        sounds?.onFocusMoved()
        if (key != null) memory?.onFocused(key)
    }
}
