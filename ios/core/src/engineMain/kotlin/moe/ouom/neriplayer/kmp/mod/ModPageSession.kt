package moe.ouom.neriplayer.kmp.mod

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.ChipsBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.ModPageView
import moe.ouom.neriplayer.mod.page.PageEdit
import moe.ouom.neriplayer.mod.page.PagerBlock
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.SliderBlock
import moe.ouom.neriplayer.mod.page.TabsBlock
import moe.ouom.neriplayer.mod.page.cardBlocks
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 一个页面现在的样子 */
@ConsistentCopyVisibility
data class ModPageLook internal constructor(
    val title: String, val parts: List<ModPart>, val actions: List<ModPageKey>,
    /** 脚本给过内容了，给过空的也算 */
    val isReady: Boolean,
    val isLoading: Boolean,
    /** 这一次没能载入的原因，之前的内容还留着 */
    val trouble: ModTrouble?,
    /** 脚本要求关掉这一页 */
    val isFinished: Boolean,
    /** 模组关掉了、收回了权限，或者新版本里没有这一页 */
    val isGone: Boolean,
    /** 左右留多宽，页面没有写时为 null */
    val inset: Double?,
    private val running: Set<Long>
) {
    /** 点了还没做完 */
    fun isRunning(press: ModPress): Boolean = press.action.run?.let(running::contains) == true
}

/** 页面用在哪里。[CARD] 是放在别的页面里的一小块，只有开头的几块；[HOME] 当首页用；[DIALOG] 画在弹窗里，不用登记过 */
enum class ModPageUse { PAGE, CARD, HOME, DIALOG }

/**
 * 一个打开着的模组页面，单独打开的和标签里的都用它。都在主线程调用
 *
 * 点过的动作不跟着页面走：用户点了马上返回，脚本也会把它做完，做不成时照样提示
 */
class ModPageSession internal constructor(
    val link: ModPageLink, private val manager: ModManager, private val songs: SongBridge, ui: CoroutineScope, private val acts: ModActs,
    private val use: ModPageUse, private val openPage: (ModPageLink) -> Unit, private val openLink: (String) -> Unit
) {
    private class Typed(val edit: PageEdit, val job: Job)

    private val scope = ui + SupervisorJob(ui.coroutineContext[Job])

    /** 页面是照着哪个版本、哪个账号画的。弹窗正开着时登录，里面的内容还要留着，所以它不看账号 */
    private data class Edition(val sha256: String, val signIn: Long?)

    /** 换了账号就换成新的。上一个账号的标题、内容和没填完的输入都跟着旧的走，它还没做完的事也不会写到新的上面 */
    private val opened = MutableStateFlow(open())
    private val view: ModPageView get() = opened.value
    private var isSeen = true
    private val maker = ModPartMaker(songs)
    private val gone = MutableStateFlow(false)
    private val typed = LinkedHashMap<String, Typed>()

    /** 已经交给脚本、可能还没做完的改动和点击 */
    private val edits = ArrayList<Job>()
    private val presses = ArrayList<Job>()

    /** 是谁的页面，要用户填写密码时得说清楚 */
    val owner: String get() = manager.find(link.modId)?.manifest?.name.orEmpty()

    init {
        scope.launch {
            manager.awaitLoaded()
            // 首页先画上次最后的样子，不等脚本启动
            if (use == ModPageUse.HOME) view.restore()
            // 更新以后重新启动要几秒，标签还在，页面也不能先说自己关掉了
            var drawn: Edition? = null
            manager.steadyMods.filterNotNull().map(::edition).distinctUntilChanged().collectLatest { edition ->
                if (edition == null) {
                    // 换新版本时有一小会儿什么也没登记，不能闪一下“已关闭”
                    delay(GONE_AFTER)
                    gone.value = true
                } else {
                    gone.value = false
                    val moved = drawn.let { it != null && it.signIn != edition.signIn }
                    drawn = edition
                    if (moved) startOver()
                    view.renew()
                }
            }
        }
    }

    private fun open(): ModPageView =
        manager.pages.run { if (use == ModPageUse.HOME) openHome(link.modId, link.target) else open(link.modId, link.target) }

    private suspend fun startOver() {
        takeTyped()
        retire()
        opened.value = open()
        if (!isSeen) view.setShown(false)
    }

    /** 换了源码就是另一个版本，正开着的页面跟着重新载入。换了账号也一样 */
    private fun edition(installed: List<InstalledMod>): Edition? = installed.firstOrNull { it.id == link.modId }?.takeIf(::offers)
        ?.let { mod -> Edition(mod.sha256, if (use == ModPageUse.DIALOG) null else mod.signIn) }

    private fun offers(mod: InstalledMod): Boolean =
        if (use == ModPageUse.DIALOG) mod.running && mod.isGranted(ModPermission.Page) else ModBars.pages(mod).any { it.id == link.target.page }

    /** 同时只有一处在看 */
    fun observe(onChange: (ModPageLook) -> Unit): Subscription = Subscription(scope.launch {
        combine(opened.flatMapLatest { it.state }, gone, ::Pair).collect { (state, isGone) -> onChange(look(state, isGone)) }
    })

    private suspend fun look(state: ModPageState, isGone: Boolean) = ModPageLook(
        state.title, maker.parts(if (use == ModPageUse.CARD) cardBlocks(state.blocks) else state.blocks), state.actions.map(maker::button), state.ready, state.loading, state.error?.let(::troubleOf), state.finished,
        isGone, inset(), state.running
    )

    /** 放在别的页面里时，由那一页决定 */
    private fun inset(): Double? = if (use == ModPageUse.CARD || use == ModPageUse.DIALOG) null
    else manager.find(link.modId)?.contributions?.pages?.firstOrNull { it.id == link.target.page }?.inset?.coerceIn(NARROWEST, WIDEST)?.toDouble()

    /** 被别的页面盖住或者退到后台时，脚本停下定时的更新 */
    fun setShown(isShown: Boolean) {
        isSeen = isShown
        scope.launch { view.setShown(isShown) }
    }

    @Throws(CancellationException::class)
    suspend fun refresh() = view.load()

    fun retry() {
        scope.launch { view.load() }
    }

    /** 页面代替的那个音源变了，重新取一遍。没有在看时等看到了再取 */
    fun renew() {
        scope.launch { view.renew() }
    }

    fun dismissTrouble() = view.dismissError()

    fun more(key: String) {
        scope.launch { view.more(key) }
    }

    fun act(press: ModPress) {
        press.action.open?.let { openPage(ModPageLink(link.modId, it)) }
        val run = press.action.run ?: return
        val view = view
        // 刚输入的内容可能还没告诉脚本，或者脚本还没存好，“保存”这样的按钮要用到它
        val telling = edits.filter(Job::isActive)
        val waiting = takeTyped()
        presses.keep(acts.run(link.modId, "page action") {
            withTimeoutOrNull(EDIT_WAIT) { telling.joinAll() }
            waiting.forEach { view.settle(it) }
            view.press(run, press.value)
        })
    }

    /** 点了文字里的一截：脚本给的操作，或者先问过用户再打开的网页 */
    fun act(span: ModSpan) = span.press?.let(::act) ?: span.url?.let(openLink) ?: Unit

    /** 点了一首由脚本处理点击的歌 */
    fun act(part: ModPart.Songs, song: Song) {
        part.action?.let { act(ModPress(it, ModSongs.describe(songs.item(song)))) }
    }

    fun setSwitch(key: String, isOn: Boolean) = change(key, JsonPrimitive(isOn))

    /** 按步长取整，不把 0.30000001 这样的数交给脚本 */
    fun setNumber(key: String, value: Double) {
        val block = block(key) as? SliderBlock ?: return
        change(key, JsonPrimitive(ModField.rounded(value, block.min.toDouble(), block.max.toDouble(), block.step.toDouble())))
    }

    /** 选了第几项 */
    fun pick(key: String, index: Int) {
        val value = when (val block = block(key)) {
            is TabsBlock -> block.options.getOrNull(index)?.value
            is SelectBlock -> block.options.getOrNull(index)?.value
            is PagerBlock -> block.pages.getOrNull(index)?.option?.value
            is ChipsBlock -> block.options.getOrNull(index)?.let(block::toggled)
            else -> null
        }
        change(key, value ?: return)
    }

    private fun block(key: String) = view.state.value.find(key)

    /** 弹窗里的一页：写了编号的控件现在填了什么 */
    internal val values: Map<String, JsonElement> get() = view.state.value.values()

    /** 脚本自己关掉这一页时交出来的 */
    internal val answer: JsonElement? get() = view.state.value.answer

    private fun change(key: String, value: JsonElement) = settle(view.edit(key, value), submit = false)

    /** 每敲一个字都马上记下来，停一下才告诉脚本 */
    fun type(key: String, text: String) {
        typed.remove(key)?.job?.cancel()
        val edit = view.edit(key, JsonPrimitive(text)) ?: return
        typed[key] = Typed(edit, scope.launch {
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
    fun textOf(key: String): String = (block(key) as? InputBlock)?.value.orEmpty()

    private fun settle(edit: PageEdit?, submit: Boolean) {
        val view = view
        if (edit != null) edits.keep(acts.run(link.modId, "page control") { view.settle(edit, submit) })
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

    fun close() {
        takeTyped().forEach { settle(it, submit = false) }
        scope.cancel()
        retire()
    }

    /** 脚本手里的页面一关，还没轮到的动作就找不到它了，所以等都做完再关 */
    private fun retire() {
        val view = view
        val left = (edits + presses).filter(Job::isActive)
        if (left.isEmpty()) return view.close()
        acts.run(link.modId, "page close") {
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
        val GONE_AFTER = 1.seconds

        const val NARROWEST = 8f
        const val WIDEST = 64f

        /** 改动迟迟做不完时，按钮不能一直没有反应 */
        val EDIT_WAIT = 10.seconds
    }
}
