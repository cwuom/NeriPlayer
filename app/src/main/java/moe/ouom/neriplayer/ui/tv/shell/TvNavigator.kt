package moe.ouom.neriplayer.ui.tv.shell

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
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
import moe.ouom.neriplayer.ui.tv.collection.TvCollection

internal enum class TvSection(@StringRes val labelRes: Int, val icon: ImageVector) {
    Home(AppR.string.nav_home, Icons.Rounded.Home),
    Library(AppR.string.nav_library, Icons.Rounded.LibraryMusic),
    Search(CoreCommonR.string.action_search, Icons.Rounded.Search),
    Settings(AppR.string.nav_settings, Icons.Rounded.Settings)
}

internal sealed interface TvPage {
    val key: String

    data class Root(val section: TvSection) : TvPage {
        override val key get() = "root:${section.name}"
    }

    data class Songs(val collection: TvCollection) : TvPage {
        override val key get() = "songs:${collection.key}"
    }
}

/** 一页离开时焦点停在哪一项，返回时放回去 */
@Stable
internal class TvFocusMemory {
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
internal class TvNavigator(sectionState: MutableState<TvSection>) {
    var section by sectionState
        private set
    private val details = mutableStateListOf<TvPage>()
    private val memories = HashMap<String, TvFocusMemory>()

    val page: TvPage get() = details.lastOrNull() ?: TvPage.Root(section)
    val canGoBack: Boolean get() = details.isNotEmpty()
    val depth: Int get() = details.size

    /** 还开着的页面，从最底下的一级到现在这一页 */
    val pageKeys: List<String> get() = listOf(TvPage.Root(section).key) + details.map { it.key }

    fun memoryOf(page: TvPage): TvFocusMemory = memories.getOrPut(page.key, ::TvFocusMemory)

    fun select(target: TvSection) {
        if (target == section && details.isEmpty()) return
        details.clear()
        memories.clear()
        section = target
    }

    fun open(target: TvPage) {
        if (page == target) return
        memoryOf(page).rememberForReturn()
        details += target
    }

    fun back(): Boolean {
        val left = details.removeLastOrNull() ?: return false
        memories.remove(left.key)
        return true
    }
}

@Composable
internal fun rememberTvNavigator(): TvNavigator {
    val section = rememberSaveable { mutableStateOf(TvSection.Home) }
    return remember(section) { TvNavigator(section) }
}
