package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** 长按一个开始多选，全部取消以后还在多选里，要退出才结束 */
@Stable
internal class RoamingSelection<K> {
    var active by mutableStateOf(false)
        private set
    var keys by mutableStateOf<Set<K>>(emptySet())
        private set

    /** 已经在多选时，长按和点一下是一样的 */
    fun hold(key: K) {
        if (active) toggle(key) else keys = setOf(key)
        active = true
    }

    fun toggle(key: K) {
        keys = if (key in keys) keys - key else keys + key
    }

    fun toggleAll(all: Collection<K>) {
        keys = if (keys.containsAll(all)) emptySet() else all.toSet()
    }

    fun exit() {
        active = false
        keys = emptySet()
    }
}

/** [key] 变了就是另一页，不再带着原来选的。返回键先退出多选 */
@Composable
internal fun <K> rememberRoamingSelection(key: Any?): RoamingSelection<K> {
    val selection = remember(key) { RoamingSelection<K>() }
    BackHandler(selection.active) { selection.exit() }
    return selection
}
