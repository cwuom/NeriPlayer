package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedButton

/** 模组的一个页面和交给它的参数。参数不同就是另一个页面 */
@ConsistentCopyVisibility
data class ModPageLink internal constructor(val modId: String, internal val target: ModPageTarget) {
    /** 打开的其实是它自己音源里的一张歌单，用 [ModPlaces.playlist] 取 */
    val isPlaylist: Boolean get() = target.playlist != null
    val id: String get() = "$modId/${target.page}/${target.params}${target.playlist ?: ""}"
}

/** 顶栏上的一个按钮。[badge] 是空文字时只画一个小圆点，null 是没有。点了以后开 [page]，没有时要问脚本 */
@ConsistentCopyVisibility
data class ModBarItem internal constructor(
    val modId: String, val modName: String, val id: String, val title: String, val badge: String?, val shapes: List<ModShape>, val page: ModPageLink?
) {
    internal companion object {
        fun of(placed: PlacedButton) = with(placed.button) {
            ModBarItem(placed.modId, placed.modName, id, title, badge, icon?.shapes().orEmpty(), page?.let { ModPageLink(placed.modId, it) })
        }
    }
}

enum class ModBar { HOME, LIBRARY, EXPLORE }

/** 模组放在各处的入口和它们打开的页面 */
class ModPlaces internal constructor(
    private val manager: ModManager, private val sources: ModSources, private val songs: SongBridge, private val screen: HostScreen,
    private val ui: CoroutineScope, private val act: ModActs
) {
    /** 模组停用或者收回权限以后，按钮当场就没了 */
    fun observe(bar: ModBar, onChange: (List<ModBarItem>) -> Unit): Subscription {
        val place = when (bar) {
            ModBar.HOME -> ModBars.HOME
            ModBar.LIBRARY -> ModBars.LIBRARY
            ModBar.EXPLORE -> ModBars.EXPLORE
        }
        return Subscription(ui.launch { manager.mods.map { ModBars.buttons(it, place).map(ModBarItem::of) }.distinctUntilChanged().collect { onChange(it) } })
    }

    fun press(item: ModBarItem) {
        val page = item.page
        if (page != null) screen.surface?.open(page) else act.run(item.modId, "button ${item.id}") { manager.pressBar(item.modId, item.id) }
    }

    /** 用完要 [ModPageSession.close] */
    fun open(link: ModPageLink): ModPageSession = ModPageSession(link, manager, songs, ui, act) { screen.surface?.open(it) }

    /** [link] 指的歌单。模组已经不在了时为 null */
    fun playlist(link: ModPageLink): CollectionRef? = link.target.playlist?.let { sources.playlist(link.modId, it) }
}
