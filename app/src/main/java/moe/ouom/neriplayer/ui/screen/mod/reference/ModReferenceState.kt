package moe.ouom.neriplayer.ui.screen.mod.reference

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.manual.ApiTopic

/** 接口大全现在翻到哪里。[opened] 是展开着的几条 */
@Stable
internal class ModReferenceState(group: String? = null, query: String = "", opened: List<String> = emptyList()) {
    var group by mutableStateOf(group)
        private set
    var query by mutableStateOf(query)
    private val opened = mutableStateListOf<String>().apply { addAll(opened) }

    /** 还没滚到的那一条 */
    var wanted by mutableStateOf<String?>(null)
        private set

    fun arrived() {
        wanted = null
    }

    fun open(name: String) {
        group = name
        wanted = null
        opened.clear()
    }

    fun isOpen(topic: ApiTopic): Boolean = topic.name in opened

    fun toggle(topic: ApiTopic) {
        if (!opened.remove(topic.name)) opened += topic.name
    }

    /** 从别的地方跳过来，直接展开它 */
    fun show(topic: ApiTopic) {
        query = ""
        open(topic.group)
        opened += topic.name
        wanted = topic.name
    }

    /** 先退出搜索，再回到分类。已经在最外面时返回 false */
    fun back(): Boolean {
        when {
            query.isNotEmpty() -> query = ""
            group != null -> group = null
            else -> return false
        }
        return true
    }

    /** 搜索时结果盖住分类，清空以后回到原来的地方 */
    fun page(): ModReferencePage = when {
        query.isNotBlank() -> ModReferencePage.Search
        group != null -> ModReferencePage.Group(checkNotNull(group))
        else -> ModReferencePage.Home
    }

    companion object {
        val Saver: Saver<ModReferenceState, Any> = listSaver(
            save = { listOf(it.group.orEmpty(), it.query) + it.opened },
            restore = { saved -> ModReferenceState(saved[0].ifEmpty { null }, saved[1], saved.drop(2)) }
        )
    }
}

internal sealed interface ModReferencePage {
    /** 离最外面有几层，决定翻页的方向 */
    val depth: Int

    data object Home : ModReferencePage {
        override val depth = 0
    }

    data class Group(val name: String) : ModReferencePage {
        override val depth = 1
    }

    data object Search : ModReferencePage {
        override val depth = 2
    }
}

@Composable
internal fun rememberModReferenceState(): ModReferenceState = rememberSaveable(saver = ModReferenceState.Saver) { ModReferenceState() }

/** 看完一条以后能做的事：独立打开时用例子新建模组，在编辑器里时插入到光标的位置 */
internal class ModReferenceUse(val label: Int, val accepts: (ApiTopic) -> Boolean, val use: (ApiManual, ApiTopic) -> Unit)
