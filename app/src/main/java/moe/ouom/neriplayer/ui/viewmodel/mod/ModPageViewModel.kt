package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.ModPageView
import moe.ouom.neriplayer.mod.page.PageEdit
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 页面画在哪里。首页先画出上次的样子再等脚本，弹窗里的内容是临时的，没有登记过 */
internal enum class PageUse { Page, Home, Dialog }

/**
 * 一个打开着的模组页面，单独打开的和标签里的都用它
 *
 * 点过的动作不跟着页面走：用户点了马上返回，脚本也会把它做完，做不成时照样提示
 */
internal class ModPageViewModel(val link: ModPageLink, private val mods: AppMods, private val use: PageUse = PageUse.Page) : ViewModel() {
    private class Typed(val edit: PageEdit, val job: Job)

    /** 页面是照着哪个版本、哪个账号画的。弹窗正开着时登录，里面的内容还要留着，所以它不看账号 */
    private data class Edition(val sha256: String, val signIn: Long?)

    /** 换了账号就换成新的。上一个账号的标题、内容和没填完的输入都跟着旧的走，它还没做完的事也不会写到新的上面 */
    private var view by mutableStateOf(opened())
    private val typed = LinkedHashMap<String, Typed>()

    /** 已经交给脚本、可能还没做完的改动和点击 */
    private val edits = ArrayList<Job>()
    private val presses = ArrayList<Job>()
    private val viewers = HashSet<Any>()
    private var seen = true
    val state: StateFlow<ModPageState> get() = view.state

    /** 模组关掉了、收回了权限，或者新版本里没有这一页 */
    var available by mutableStateOf(true)
        private set

    /** 两边留多宽，页面没有写时为空 */
    var inset by mutableStateOf(insetIn(mods.manager.mods.value))
        private set

    /** 是谁的页面，要用户填写密码时得说清楚 */
    val owner: String get() = mods.manager.find(link.modId)?.manifest?.name.orEmpty()

    /** 用户下拉刷新，还没载入完 */
    var pulling by mutableStateOf(false)
        private set

    init {
        if (use == PageUse.Page) viewModelScope.launch { followPlaylists() }
        viewModelScope.launch {
            mods.manager.awaitLoaded()
            if (use == PageUse.Home) view.restore()
            // 更新以后重新启动要几秒，标签还在，页面也不能先说自己关掉了
            var drawn: Edition? = null
            mods.manager.steadyMods.filterNotNull().onEach { inset = insetIn(it) }.map(::edition).distinctUntilChanged().collectLatest { edition ->
                if (edition == null) {
                    // 保存新版本时有一小会儿什么也没登记，不能闪一下“已关闭”
                    delay(GONE_AFTER)
                    available = false
                } else {
                    available = true
                    val moved = drawn.let { it != null && it.signIn != edition.signIn }
                    drawn = edition
                    if (moved) startOver()
                    view.renew()
                }
            }
        }
    }

    /** 页面代替了音源那一页时，在应用里改过这个平台的歌单要重新载入。正看着搜索结果时先记下，回到页面再取 */
    private suspend fun followPlaylists() {
        mods.editedPlaylists.collect { if (it == link.modId && standsForSource()) view.renew() }
    }

    private fun standsForSource(): Boolean =
        mods.manager.find(link.modId)?.contributions?.tabs.orEmpty().any { it.source && it.page == link.target }

    private fun opened(): ModPageView =
        with(mods.manager.pages) { if (use == PageUse.Home) openHome(link.modId, link.target) else open(link.modId, link.target) }

    private suspend fun startOver() {
        takeTyped()
        retire()
        view = opened()
        if (!seen) view.setShown(false)
    }

    /** 换了源码就是另一个版本，正开着的页面跟着重新载入，写模组时存下来就看得到。换了账号也一样 */
    private fun edition(installed: List<InstalledMod>): Edition? = installed.firstOrNull { it.id == link.modId }?.takeIf(::offers)
        ?.let { mod -> Edition(mod.sha256, if (use == PageUse.Dialog) null else mod.signIn) }

    private fun insetIn(installed: List<InstalledMod>): Dp? = installed.firstOrNull { it.id == link.modId }?.contributions?.pages
        ?.firstOrNull { it.id == link.target.page }?.inset?.coerceIn(NARROWEST, WIDEST)?.dp

    private fun offers(mod: InstalledMod): Boolean =
        if (use == PageUse.Dialog) mod.running && mod.isGranted(ModPermission.Page) else ModBars.pages(mod).any { it.id == link.target.page }

    /** 同一页可以同时放在几个标签里，[viewer] 是其中一处。只要有一处看得见，就算看得见 */
    fun setShown(viewer: Any, visible: Boolean) {
        if (visible) viewers += viewer else viewers -= viewer
        val shown = viewers.isNotEmpty()
        seen = shown
        viewModelScope.launch { view.setShown(shown) }
    }

    fun refresh() {
        pulling = true
        viewModelScope.launch {
            try {
                view.load()
            } finally {
                pulling = false
            }
        }
    }

    fun retry() {
        viewModelScope.launch { view.load() }
    }

    fun dismissError() = view.dismissError()

    fun more(key: String) {
        viewModelScope.launch { view.more(key) }
    }

    fun act(action: ModPageAction, value: JsonElement? = null) {
        action.open?.let(::open)
        val run = action.run ?: return
        val view = view
        // 刚输入的内容可能还没告诉脚本，或者脚本还没存好，“保存”这样的按钮要用到它
        val telling = edits.filter(Job::isActive)
        val waiting = takeTyped()
        presses.keep(mods.act(link.modId, "page action") {
            withTimeoutOrNull(EDIT_WAIT) { telling.joinAll() }
            waiting.forEach { view.settle(it) }
            view.press(run, value)
        })
    }

    fun open(target: ModPageTarget) = mods.openPage(link.modId, target)

    /** 文字里的链接，打开之前先给用户看网址 */
    fun openLink(url: String) = mods.openLink(link.modId, url)

    fun change(key: String, value: JsonElement) = settle(view.edit(key, value), submit = false)

    /** 每敲一个字都马上记下来，停一下才告诉脚本 */
    fun type(key: String, text: String) {
        typed.remove(key)?.job?.cancel()
        val edit = view.edit(key, JsonPrimitive(text)) ?: return
        typed[key] = Typed(edit, viewModelScope.launch {
            delay(TYPING_PAUSE)
            typed.remove(key)
            settle(edit, submit = false)
        })
    }

    /** 键盘上的完成或者搜索 */
    fun submit(key: String, text: String) {
        typed.remove(key)?.job?.cancel()
        settle(view.edit(key, JsonPrimitive(text)), submit = true)
    }

    /** 输入框里现在应该是什么，脚本改过就是脚本给的 */
    fun textOf(key: String): String = (state.value.find(key) as? InputBlock)?.value.orEmpty()

    private fun settle(edit: PageEdit?, submit: Boolean) {
        val view = view
        if (edit != null) edits.keep(mods.act(link.modId, "page control") { view.settle(edit, submit) })
    }

    /** 还在等用户停笔的，拿走以后由调用的人告诉脚本 */
    private fun takeTyped(): List<PageEdit> {
        val waiting = typed.values.onEach { it.job.cancel() }.map(Typed::edit)
        typed.clear()
        return waiting
    }

    private fun MutableList<Job>.keep(job: Job) {
        removeAll { it.isCompleted }
        add(job)
    }

    override fun onCleared() {
        takeTyped().forEach { settle(it, submit = false) }
        retire()
    }

    /** 脚本手里的页面一关，还没轮到的动作就找不到它了，所以等都做完再关 */
    private fun retire() {
        val view = view
        val left = (edits + presses).filter(Job::isActive)
        if (left.isEmpty()) return view.close()
        mods.act(link.modId, "page close") {
            try {
                view.setShown(false)
                left.joinAll()
            } finally {
                view.close()
            }
        }
    }

    private companion object {
        val TYPING_PAUSE = 300.milliseconds
        const val NARROWEST = 8f
        const val WIDEST = 64f
        val GONE_AFTER = 1.seconds

        /** 改动迟迟做不完时，按钮不能一直没有反应 */
        val EDIT_WAIT = 10.seconds
    }
}
