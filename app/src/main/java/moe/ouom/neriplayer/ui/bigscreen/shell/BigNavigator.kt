package moe.ouom.neriplayer.ui.bigscreen.shell

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.region.rememberLocalOnlySetting

internal enum class BigSection(@StringRes val labelRes: Int, val icon: ImageVector) {
    Home(AppR.string.nav_home, Icons.Rounded.Home),
    Library(AppR.string.nav_library, Icons.Rounded.LibraryMusic),
    Search(CoreCommonR.string.action_search, Icons.Rounded.Search),
    Settings(AppR.string.nav_settings, Icons.Rounded.Settings)
}

/** 只听本地音乐时和手机上一样，只留媒体库和设置 */
internal fun bigSections(localOnly: Boolean): List<BigSection> =
    if (localOnly) listOf(BigSection.Library, BigSection.Settings) else BigSection.entries

internal sealed interface BigPage {
    val key: String

    data class Root(val section: BigSection) : BigPage {
        override val key get() = "root:${section.name}"
    }

    data class Songs(val collection: BigCollection) : BigPage {
        override val key get() = "songs:${collection.key}"
    }

    /** 模组自己画的一页。同一页能一层层重复打开，[level] 把它们分开，每一层有自己的内容 */
    data class Mod(val link: ModPageLink, val level: Int = 0) : BigPage {
        override val key = "mod:$level:${link.encode()}"
    }
}

/** 一页离开时焦点停在哪一项，返回时放回去 */
@Stable
internal class BigFocusMemory {
    var lastKey: String? = null
        private set
    private var restoring: String? = null

    fun onFocused(key: String) {
        lastKey = key
        restoring = null
    }

    fun rememberForReturn() {
        restoring = lastKey
    }

    fun restores(key: String): Boolean = restoring == key

    val hasTarget: Boolean get() = restoring != null

    /** 原来那一项已经不在了，改从页面开头进入 */
    fun forget() {
        restoring = null
    }
}

@Stable
internal class BigNavigator(sectionState: MutableState<BigSection>, sections: List<BigSection> = BigSection.entries) {
    var section by sectionState
        private set

    /** 导航栏上现在有的几栏 */
    var sections by mutableStateOf(sections)
        private set

    /** 一直按返回最后停在的那一栏 */
    val start: BigSection get() = sections.first()

    init {
        // 恢复出来的那一栏可能已经收起来了
        if (section !in sections) section = sections.first()
    }

    private val details = mutableStateListOf<BigPage>()
    private val memories = HashMap<String, BigFocusMemory>()

    val page: BigPage get() = details.lastOrNull() ?: BigPage.Root(section)
    val canGoBack: Boolean get() = details.isNotEmpty()
    val depth: Int get() = details.size

    /** 还开着的页面，从最底下的一级到现在这一页 */
    val pageKeys: List<String> get() = listOf(BigPage.Root(section).key) + details.map { it.key }

    fun memoryOf(page: BigPage): BigFocusMemory = memories.getOrPut(page.key, ::BigFocusMemory)

    /** 要去的那一栏收起来了就去第一栏 */
    fun select(target: BigSection) {
        val shown = if (target in sections) target else start
        if (shown == section && details.isEmpty()) return
        details.clear()
        memories.clear()
        section = shown
    }

    fun show(sections: List<BigSection>) {
        this.sections = sections
        if (section !in sections) select(start)
    }

    fun open(target: BigPage) {
        val top = page
        if (top == target || top is BigPage.Mod && target is BigPage.Mod && top.link == target.link) return
        memoryOf(top).rememberForReturn()
        details += if (target is BigPage.Mod) target.copy(level = details.size) else target
    }

    fun back(): Boolean {
        val left = details.removeLastOrNull() ?: return false
        memories.remove(left.key)
        return true
    }
}

@Composable
internal fun rememberBigNavigator(): BigNavigator {
    val sections = bigSections(rememberLocalOnlySetting())
    val section = rememberSaveable { mutableStateOf(sections.first()) }
    val navigator = remember(section) { BigNavigator(section, sections) }
    SideEffect { navigator.show(sections) }
    return navigator
}
