package moe.ouom.neriplayer.ui.screen.mod.page

import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.AppModScreen
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ModHomeDesk
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.ModPageView
import moe.ouom.neriplayer.mod.page.ModPages
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.invocation.Invocation
import org.mockito.stubbing.Answer

/** 装着一个模组、开着它的一页，页面的内容由测试来写 */
internal class FakeModPages(screen: AppModScreen? = null) {
    val state = MutableStateFlow(ModPageState("听歌报告"))
    val view: ModPageView = mock(ModPageView::class.java)
    val installed = MutableStateFlow(listOf(mod()))
    val link = ModPageLink("a.b", ModPageTarget("report"))
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val desk: ModHomeDesk = mock(ModHomeDesk::class.java)
    val manager: ModManager = mock(ModManager::class.java)
    val mods: AppMods = mock(AppMods::class.java)
    val pages: ModPages = mock(ModPages::class.java)

    /** 刚在应用里改过哪个模组的歌单 */
    val edited = MutableSharedFlow<String>(extraBufferCapacity = 1)

    init {
        `when`(view.state).thenReturn(state)
        `when`(pages.open(link.modId, link.target)).thenReturn(view)
        `when`(pages.openHome(link.modId, link.target)).thenReturn(view)
        `when`(manager.pages).thenReturn(pages)
        `when`(manager.homeDesk).thenReturn(desk)
        `when`(manager.isLoaded).thenReturn(true)
        `when`(manager.mods).thenReturn(installed)
        `when`(manager.haltNews).thenReturn(MutableStateFlow(emptyList()))
        `when`(manager.steadyMods).thenReturn(installed)
        `when`(manager.find(link.modId)).thenAnswer { installed.value.firstOrNull() }
        `when`(mods.manager).thenReturn(manager)
        `when`(mods.screen).thenReturn(screen)
        `when`(mods.editedPlaylists).thenReturn(edited)
        // 真的那个在应用的后台里做，页面关了也不会停
        `when`(mods.act(any(), any(), any())).thenAnswer { call -> background.launch { call.getArgument<suspend () -> Unit>(2)() } }
    }

    fun mod(
        sha256: String = "1", contributions: ModContributions = ModContributions(pages = listOf(ModPageSpec("report", "听歌报告"))),
        permissions: Set<String> = setOf("ui.page", "ui.bar")
    ) = InstalledMod(
        ModManifest("a.b", ModKind.Neri, "听歌报告", permissions = permissions.toList()), sha256, enabled = true, grants = permissions, contributions = contributions
    )
}

/** 让模拟对象的挂起函数真的停下来，直到 [done] 完成 */
@Suppress("UNCHECKED_CAST")
internal fun waitingFor(done: Deferred<Unit>) = Answer<Any?> { call ->
    val wait: suspend () -> Unit = { done.await() }
    // 继续执行的入口是编译器加上的参数，普通的参数表里没有它
    wait.startCoroutineUninterceptedOrReturn((call as Invocation).rawArguments.last() as Continuation<Unit>)
}

/** 模拟对象收到的是空值，参数本身不能为空时得骗过编译器 */
@Suppress("UNCHECKED_CAST")
internal fun <T> any(): T = org.mockito.ArgumentMatchers.any<T>() as T
