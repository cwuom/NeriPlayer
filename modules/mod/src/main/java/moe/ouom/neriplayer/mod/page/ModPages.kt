package moe.ouom.neriplayer.mod.page

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModAttention
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.whole
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 页面要用到的宿主能力 */
internal interface PageHost {
    fun find(modId: String): InstalledMod?

    /** 权限在里面核对。[caller] 和 [ownRequests] 的意思与 `ModManager.call` 一样 */
    suspend fun call(
        modId: String, name: String, value: JsonElement, timeoutMillis: Long, caller: ModCaller?, ownRequests: Boolean
    ): JsonElement

    /** 脚本没在运行就算了 */
    fun tell(modId: String, name: String, value: JsonElement)
    fun isRunning(modId: String): Boolean
    suspend fun songs(modId: String, values: List<JsonElement>): List<SongItem>
    suspend fun during(modId: String, trigger: ModTrigger, action: suspend () -> JsonElement): JsonElement
    fun log(modId: String, message: String)
    fun open(modId: String, target: ModPageTarget)

    /** 应用自带图标的名字和样子 */
    suspend fun glyphs(): Map<String, ModIcon> = emptyMap()

    /** 首页要在脚本启动以前就画出来，所以留着上次的样子 */
    fun frames(modId: String, target: ModPageTarget): PageFrames? = null
}

/** 模组的页面。没有页面开着的时候这里是空的 */
class ModPages internal constructor(private val host: PageHost, private val attention: ModAttention) {
    private val numbers = AtomicLong()
    private val views = ConcurrentHashMap<Long, ModPageView>()

    /** 建好以后还是空的，由调用者 [ModPageView.load]。[target] 指的是歌单时不能用它打开 */
    fun open(modId: String, target: ModPageTarget): ModPageView = open(modId, target, ModTrigger.Tap)

    /** 和 [open] 一样，另外记着最后画出来的样子，下次可以先 [ModPageView.restore] */
    fun openHome(modId: String, target: ModPageTarget): ModPageView = open(modId, target, ModTrigger.Tap, host.frames(modId, target))

    internal fun open(modId: String, target: ModPageTarget, trigger: ModTrigger, frames: PageFrames? = null): ModPageView {
        val title = host.find(modId)?.contributions?.pages?.firstOrNull { it.id == target.page }?.title.orEmpty()
        val view = ModPageView(modId, target.page, target.params, title, numbers.incrementAndGet(), host, trigger, frames) { views.remove(it.number) }
        views[view.number] = view
        return view
    }

    /**
     * 不显示在屏幕上，只说出页面画出来是什么样
     *
     * [given] 里可以写 `params`；写了 `tap` 就先点那一处再看，它是按钮或者一行的文字，也可以是内容块的编号，
     * `value` 是点了以后交给脚本的值
     */
    internal suspend fun look(modId: String, page: String, given: JsonObject, trigger: ModTrigger): JsonObject {
        val view = open(modId, ModPageTarget(page, given["params"] as? JsonObject ?: JsonObject(emptyMap())), trigger)
        try {
            view.load()
            view.state.value.error?.let { throw it }
            val name = (given["tap"] as? JsonPrimitive)?.contentOrNull ?: return PageOutline.describe(view.state.value)
            val touch = PageOutline.find(view.state.value, name) ?: throw IOException("there is nothing to tap called $name")
            touch.action.open?.let { return JsonObject(mapOf("opens" to PageOutline.describe(it))) }
            val value = given["value"] ?: touch.value
            if (touch.control) view.edit(touch.id, value as? JsonPrimitive ?: value as? JsonArray ?: JsonPrimitive("$value"))?.let { view.settle(it, submit = true) }
            else view.press(checkNotNull(touch.action.run), value)
            return PageOutline.describe(view.state.value)
        } finally {
            view.close()
        }
    }

    /** 正看着这个模组的页面，脚本先别关 */
    internal fun isWatching(modId: String): Boolean = views.values.any { it.modId == modId && it.shown }

    internal val operations: Map<String, Operation> = mapOf(
        "page.show" to onView { input -> show(input) },
        "page.update" to onView { input -> update(input) },
        "page.back" to onView { input -> finish(input["answer"]) },
        "ui.openPage" to Operation(ModPermission.Page) { mod, input ->
            attention.require(mod.id, silent = false)
            openFrom(mod, BlockReader.targetOf(input) ?: throw IOException("openPage needs a page id, { page, params }, { playlist }, { album } or { artist }, and params up to 8000 characters"))
            JsonNull
        }
    )

    private fun openFrom(mod: InstalledMod, target: ModPageTarget) {
        if (!target.isNative && mod.contributions.pages.none { it.id == target.page }) throw IOException("there is no page ${target.page}")
        if (attention.isTapped(mod.id)) host.open(mod.id, target)
        else host.log(mod.id, "a tap on the phone would open ${target.page.ifEmpty { "the ${PageOutline.describe(target).keys.first()}" }} here")
    }

    /** 只能动自己打开着的页面。已经关掉的当作做完了，脚本不用管用户什么时候离开 */
    private fun onView(run: suspend ModPageView.(JsonObject) -> Unit) = Operation(ModPermission.Page) { mod, input ->
        views[input.whole("view")]?.takeIf { it.modId == mod.id }?.run(input as JsonObject)
        JsonNull
    }
}
