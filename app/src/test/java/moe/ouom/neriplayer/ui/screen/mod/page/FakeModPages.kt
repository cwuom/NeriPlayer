package moe.ouom.neriplayer.ui.screen.mod.page

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.mod.AppModScreen
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.ModPageView
import moe.ouom.neriplayer.mod.page.ModPages
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** 装着一个模组、开着它的一页，页面的内容由测试来写 */
internal class FakeModPages(screen: AppModScreen? = null) {
    val state = MutableStateFlow(ModPageState("听歌报告"))
    val view: ModPageView = mock(ModPageView::class.java)
    val installed = MutableStateFlow(listOf(mod()))
    val link = ModPageLink("a.b", ModPageTarget("report"))
    private val manager = mock(ModManager::class.java)
    val mods: AppMods = mock(AppMods::class.java)

    init {
        val pages = mock(ModPages::class.java)
        `when`(view.state).thenReturn(state)
        `when`(pages.open(link.modId, link.target)).thenReturn(view)
        `when`(manager.pages).thenReturn(pages)
        `when`(manager.mods).thenReturn(installed)
        `when`(manager.find(link.modId)).thenAnswer { installed.value.firstOrNull() }
        `when`(mods.manager).thenReturn(manager)
        `when`(mods.screen).thenReturn(screen)
        // 真的那个在应用的后台里做，做完之前不会返回
        `when`(mods.act(any(), any(), any())).thenAnswer { call -> runBlocking { call.getArgument<suspend () -> Unit>(2)() } }
    }

    fun mod(
        sha256: String = "1", contributions: ModContributions = ModContributions(pages = listOf(ModPageSpec("report", "听歌报告"))),
        permissions: Set<String> = setOf("ui.page", "ui.bar")
    ) = InstalledMod(
        ModManifest("a.b", ModKind.Neri, "听歌报告", permissions = permissions.toList()), sha256, enabled = true, grants = permissions, contributions = contributions
    )
}

/** 模拟对象收到的是空值，参数本身不能为空时得骗过编译器 */
@Suppress("UNCHECKED_CAST")
internal fun <T> any(): T = org.mockito.ArgumentMatchers.any<T>() as T
