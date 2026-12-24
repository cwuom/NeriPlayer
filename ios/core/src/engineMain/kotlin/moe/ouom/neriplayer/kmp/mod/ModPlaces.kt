package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedButton

/** 模组的一个页面和交给它的参数。参数不同就是另一个页面 */
@ConsistentCopyVisibility
data class ModPageLink internal constructor(val modId: String, internal val target: ModPageTarget) {
    /** 打开的其实是它自己音源里的歌单、专辑、歌手或者一排完整的内容，用 [ModPlaces.collection] 取 */
    val isCollection: Boolean get() = target.isNative
    val id: String
        get() = "$modId/${target.page}/${target.params}" + listOfNotNull(target.playlist, target.album, target.artist, target.section).joinToString("")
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

enum class ModBar { HOME, LIBRARY, EXPLORE, PLAYER, PLAYLIST, ALBUM, ARTIST, SETTINGS }

/** 模组放在应用自己的页面里的一块，内容是 [page] 那一页的前面几块。[title] 为空时不写标题 */
@ConsistentCopyVisibility
data class ModCardItem internal constructor(val modId: String, val modName: String, val id: String, val title: String, val page: ModPageLink) {
    val key: String get() = "${page.id}/$id"
}

/** 模组放在各处的入口和它们打开的页面 */
class ModPlaces internal constructor(
    private val manager: ModManager, private val sources: ModSources, private val songs: SongBridge, private val screen: HostScreen, private val ui: CoroutineScope, private val act: ModActs
) {
    /** 模组停用或者收回权限以后，按钮当场就没了 */
    fun observe(bar: ModBar, onChange: (List<ModBarItem>) -> Unit): Subscription =
        Subscription(ui.launch { manager.mods.map { ModBars.buttons(it, bar.top).map(ModBarItem::of) }.distinctUntilChanged().collect { onChange(it) } })

    fun observeCards(bar: ModBar, onChange: (List<ModCardItem>) -> Unit): Subscription = Subscription(ui.launch {
        manager.mods.map { mods ->
            ModBars.cards(mods, bar.place).map { ModCardItem(it.modId, it.modName, it.id, it.title.orEmpty(), ModPageLink(it.modId, it.target)) }
        }.distinctUntilChanged().collect { onChange(it) }
    })

    /** 在 [about] 那一页上打开 [page] */
    fun page(page: ModPageLink, about: ModAbout?) = ModPageLink(page.modId, manager.pageFor(page.target, about?.subject))

    fun press(item: ModBarItem, about: ModAbout?) {
        val page = item.page
        if (page != null) open(page(page, about))
        else act.run(item.modId, "button ${item.id}") { manager.pressBar(item.modId, item.id, about?.subject) }
    }

    fun open(link: ModPageLink) {
        screen.surface?.open(link)
    }

    /** 用完要 [ModPageSession.close] */
    fun session(link: ModPageLink, use: ModPageUse): ModPageSession =
        ModPageSession(link, manager, songs, ui, act, use, openPage = { screen.surface?.open(it) }) { openLink(link.modId, it) }

    /** 用户点了模组写在文字里的链接。和脚本自己打开网页要一样的权限，也先给用户看网址 */
    private fun openLink(modId: String, url: String) = act.run(modId, "link") {
        manager.find(modId)?.let { mod ->
            if (!mod.isGranted(ModPermission.Share)) throw ModDeniedException(ModPermission.Share, "a link in a page needs ui.share")
            screen.open(mod.manifest.name, url)
        }
    }

    /** [link] 指的歌单、专辑或者歌手。模组已经不在了时为 null */
    fun collection(link: ModPageLink): CollectionRef? = sources.collection(link.modId, link.target)

    private val ModBar.place: String
        get() = when (this) {
            ModBar.HOME -> "home"
            ModBar.LIBRARY -> ModBars.LIBRARY_TAB
            ModBar.EXPLORE -> ModBars.EXPLORE_TAB
            ModBar.PLAYER -> "player"
            ModBar.PLAYLIST -> ModSubject.PLAYLIST
            ModBar.ALBUM -> ModSubject.ALBUM
            ModBar.ARTIST -> ModSubject.ARTIST
            ModBar.SETTINGS -> "settings"
        }

    private val ModBar.top: String get() = "$place.top"
}
