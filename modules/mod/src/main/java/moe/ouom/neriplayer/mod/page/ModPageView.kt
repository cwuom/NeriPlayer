package moe.ouom.neriplayer.mod.page

import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.consent.ModCaller

/**
 * 一个页面现在的样子
 *
 * [ready] 表示脚本给过内容了，给过空的也算。[error] 是这一次没能载入的原因，之前的内容还留着。
 * [running] 是点了还没做完的动作，[finished] 是脚本要求关掉这一页，[answer] 是这时交出来的结果，[revision] 在整页换过以后变大
 */
data class ModPageState(
    val title: String,
    val blocks: List<ModBlock> = emptyList(),
    val actions: List<ModPageButton> = emptyList(),
    val ready: Boolean = false,
    val loading: Boolean = false,
    val error: IOException? = null,
    val running: Set<Long> = emptySet(),
    val finished: Boolean = false,
    val revision: Long = 0L,
    val answer: JsonElement? = null
) {
    /** 装在里面的也算 */
    fun find(key: String): ModBlock? = blocks.findBlock(key)

    /** 写了编号的控件现在是什么值，弹窗用它回答 */
    fun values(): Map<String, JsonElement> = blocks.everyBlock().filterIsInstance<ModValueBlock>().filter { '#' !in it.key }
        .mapNotNull { block -> block.shown?.let { block.key to it } }.toMap()
}

/**
 * 一个打开着的页面，由 [ModPages.open] 建立，用完必须 [close]
 *
 * 看得见的时候脚本一直留着，离开以后和平时一样，闲置一会儿就关掉；回来时脚本已经不在了就重新载入
 */
class ModPageView internal constructor(
    val modId: String, private val page: String, private val params: JsonObject, title: String,
    internal val number: Long, private val host: PageHost, private val trigger: ModTrigger, private val frames: PageFrames? = null,
    private val onClosed: (ModPageView) -> Unit
) {
    private val content = MutableStateFlow(ModPageState(title))
    val state: StateFlow<ModPageState> = content.asStateFlow()
    private val applying = Mutex()
    private val turning = Mutex()
    private val told = HashSet<String>()
    private val edits = PageEdits()
    private var appliedAt = TimeSource.Monotonic.markNow() - UPDATE_INTERVAL

    @Volatile
    internal var shown = true
        private set

    @Volatile
    private var expired = false

    /** 打开、下拉刷新和重试都是它。失败时写进 [ModPageState.error]，不抛出 */
    suspend fun load() {
        expired = false
        content.update { it.copy(loading = true, error = null) }
        try {
            val answer = call("page.load", LOAD_TIMEOUT_MILLIS) {
                put("page", page)
                put("params", params)
            }
            if (answer is JsonObject) show(answer)
            content.update { it.copy(ready = true) }
        } catch (error: IOException) {
            if (frames != null) note(error.message ?: "Home could not be loaded")
            content.update { it.copy(error = error) }
        } finally {
            content.update { it.copy(loading = false) }
        }
        // 脚本还在启动时说过的“看不见了”它没有收到，新建好的页面会以为自己看得见
        if (!shown) tellShown()
    }

    private fun tellShown() = host.tell(modId, "page.shown", message { put("shown", shown) })

    /** 先画上次最后的样子，不等脚本启动 */
    suspend fun restore() {
        val saved = frames?.read() ?: return
        val reader = reader() ?: return
        val blocks = reader.blocks((saved["blocks"] as? JsonArray).orEmpty())
        if (blocks.isEmpty()) return
        val title = BlockFields(saved).text("title", "")
        content.update { if (it.ready) it else it.copy(title = title.ifBlank { it.title }, blocks = blocks, ready = true) }
    }

    fun dismissError() = content.update { it.copy(error = null) }

    /** 用户点了一下。同一个动作还没做完时不重复做；脚本没能做成时抛出 */
    suspend fun press(run: Long, value: JsonElement? = null) {
        if (run in content.value.running) return
        content.update { it.copy(running = it.running + run) }
        try {
            send(run, value)
        } finally {
            content.update { it.copy(running = it.running - run) }
        }
    }

    /** 用户改了一个控件，马上显示新的值。随后用 [settle] 告诉脚本，打字时可以等停下来再说 */
    fun edit(key: String, value: JsonElement): PageEdit? {
        val block = content.value.find(key) as? ModValueBlock ?: return null
        return edits.begin(block, value).also { put(key, it.value) }
    }

    /** 接着又改时不等前一次做完。脚本没能做成时换回原来的值并抛出。[submit] 是按了键盘上的完成或者搜索 */
    suspend fun settle(edit: PageEdit, submit: Boolean = false) {
        var done = false
        try {
            if (!tell(edit, submit)) tell(edit, submit)
            done = true
        } finally {
            edits.end(edit, done)?.let { put(edit.key, it) }
        }
        if (edit.held == null) return
        delay(REDRAW_WAIT_MILLIS)
        edits.refused(edit)?.let { put(edit.key, it) }
    }

    /** 脚本已经重新启动过时返回 false，这时页面重新载入过了，再说一次就行 */
    private suspend fun tell(edit: PageEdit, submit: Boolean): Boolean {
        val block = content.value.find(edit.key) as? ModValueBlock ?: return true
        val run = (block as? InputBlock)?.onSubmit?.takeIf { submit } ?: block.onChange ?: return true
        return send(run, edit.value)
    }

    private fun put(key: String, value: JsonElement) = replace(key) { (it as? ModValueBlock)?.with(value) ?: it }

    private fun replace(key: String, change: (ModBlock) -> ModBlock) =
        content.update { state -> state.copy(blocks = state.blocks.replacing(key, change)) }

    private suspend fun send(run: Long, value: JsonElement?): Boolean {
        val answer = host.during(modId, trigger) {
            call("page.run", ACTION_TIMEOUT_MILLIS, trigger.caller()) {
                put("run", run)
                value?.let { put("value", it) }
            }
        }
        if (!isGone(answer)) return true
        load()
        return false
    }

    /** 列表快翻到底了，接着取下一页。没取到时停下来等用户重试 */
    suspend fun more(key: String) = turning.withLock { turnPage(key, paged(key)?.paging ?: return@withLock) }

    private suspend fun turnPage(key: String, from: ModPaging) {
        try {
            val answer = call("page.more", LOAD_TIMEOUT_MILLIS) {
                put("run", from.run)
                put("block", key)
                put("page", from.next)
            }
            if (isGone(answer)) return load()
            append(key, from, answer as? JsonObject ?: JsonObject(emptyMap()))
        } catch (error: IOException) {
            note(error.message ?: "the next page could not be loaded")
            revise(key) { block -> if (paged(key)?.paging == from) reader()?.append(block as ModPagedBlock, NOTHING, from.copy(failed = true)) else null }
        }
    }

    private suspend fun append(key: String, from: ModPaging, answer: JsonObject) = revise(key) { block ->
        // 等的时候整页换过内容，这一页已经接不上了
        if (block !is ModPagedBlock || block.paging != from) return@revise null
        val items = answer["items"] as? JsonArray ?: NOTHING
        val wanted = (answer["hasMore"] as? JsonPrimitive)?.booleanOrNull == true && items.isNotEmpty()
        val full = block.size + items.size >= MAX_LISTED
        if (wanted && full) note("a list stops at $MAX_LISTED items")
        reader()?.append(block, items, from.copy(next = from.next + 1, failed = false).takeIf { wanted && !full })
    }

    private fun paged(key: String): ModPagedBlock? = content.value.find(key) as? ModPagedBlock

    /** 模组更新过或者重新打开了。看得见时马上重新载入，看不见时等用户回来。[emptied] 时原来的内容不能再让人看见 */
    suspend fun renew(emptied: Boolean = false) {
        if (emptied) content.update { ModPageState(it.title, revision = it.revision, running = it.running) }
        if (shown) load() else expired = true
    }

    /** 页面被别的内容盖住或者应用退到后台时告诉脚本停下定时的更新 */
    suspend fun setShown(visible: Boolean) {
        if (shown == visible) return
        shown = visible
        if (visible && (expired || content.value.ready && !host.isRunning(modId))) load()
        else tellShown()
    }

    fun close() {
        shown = false
        onClosed(this)
        host.tell(modId, "page.close", message {})
    }

    // ---------- 脚本送来的内容 ----------

    /** 先送出的内容可能后到，按编号认先后 */
    internal suspend fun show(input: JsonObject) = applying.withLock {
        val revision = input.revision()
        if (revision <= content.value.revision) return@withLock
        val reader = reader() ?: return@withLock
        val blocks = reader.blocks((input["blocks"] as? JsonArray).orEmpty()).changingEvery(edits::kept)
        val given = BlockFields(input)
        val actions = given.items("actions")?.take(MAX_ACTIONS)?.map { reader.button(it, ModPageButton()) }.orEmpty()
        content.update {
            it.copy(title = given.text("title", "").ifBlank { it.title }, blocks = blocks, actions = actions, ready = true, error = null, revision = revision)
        }
        frames?.keep(input)
    }

    /** 接连更新时留出间隔，脚本等前一次画完才送下一次，中间的自然就合并了 */
    internal suspend fun update(input: JsonObject) {
        val revision = input.revision()
        withTimeoutOrNull(CONTENT_WAIT_MILLIS) { content.first { it.revision >= revision } }
        pace()
        for (item in BlockFields.objects(input["blocks"] ?: NOTHING)) {
            val key = (item["id"] as? JsonPrimitive)?.contentOrNull ?: continue
            val fields = item["change"] as? JsonObject ?: continue
            if (content.value.revision != revision) return
            if (content.value.find(key) == null) note("there is no block with the id $key to update")
            revise(key, revision) { block ->
                if ("value" in fields) edits.forget(key)
                reader(content.value.blocks.keysBeside(block))?.change(block, fields)?.let(::keepInside)
            }
        }
    }

    /** 换进来的内容里可能有用户正在改的控件 */
    private fun keepInside(block: ModBlock): ModBlock = if (block is ModHolderBlock) block.withInside { it.changingEvery(edits::kept) } else block

    internal fun finish(answer: JsonElement? = null) = content.update { it.copy(finished = true, answer = answer) }

    private suspend fun pace() = applying.withLock {
        val wait = UPDATE_INTERVAL - appliedAt.elapsedNow()
        if (wait.isPositive()) delay(wait)
        appliedAt = TimeSource.Monotonic.markNow()
    }

    /** 排队的时候整页可能已经换过，[revision] 对不上的就是改给上一页的 */
    private suspend fun revise(key: String, revision: Long? = null, change: suspend (ModBlock) -> ModBlock?) = applying.withLock {
        if (revision != null && content.value.revision != revision) return@withLock
        val block = content.value.find(key) ?: return@withLock
        val changed = change(block) ?: return@withLock
        if (changed != block) replace(key) { changed }
    }

    /** [taken] 是这次不动的那些内容的编号，换进来的不能和它们重复 */
    private suspend fun reader(taken: Set<String> = emptySet()): BlockReader? {
        val mod = host.find(modId) ?: return null
        return BlockReader(mod, { host.songs(modId, it) }, ::note, host.glyphs()::get, taken)
    }

    /** 同一句话只写一次，每秒更新的页面才不会把日志刷满 */
    private fun note(message: String) {
        if (synchronized(told) { told.size < MAX_NOTES && told.add(message) }) host.log(modId, "page $page: $message")
    }

    /** 载入和翻页也有人在等，只是没有点过哪一项，所以同一项权限只问一次。首页是跟着应用一起打开的，一次也不问 */
    private suspend fun call(
        name: String, timeoutMillis: Long, caller: ModCaller? = trigger.caller()?.takeIf { frames == null }?.let { ModCaller(tapped = false) },
        more: JsonObjectBuilder.() -> Unit
    ): JsonElement = host.call(modId, name, message(more), timeoutMillis, caller, ownRequests = trigger == ModTrigger.Trial)

    private fun message(more: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("view", number)
        put("revision", content.value.revision)
        more()
    }

    private fun isGone(answer: JsonElement): Boolean = (answer as? JsonObject)?.containsKey("gone") == true

    private fun JsonObject.revision(): Long = (this["revision"] as? JsonPrimitive)?.longOrNull ?: 0L

    private companion object {
        const val LOAD_TIMEOUT_MILLIS = 60_000L

        /** 做到一半可能要等用户在弹窗里选 */
        const val ACTION_TIMEOUT_MILLIS = 5L * 60 * 1000
        const val CONTENT_WAIT_MILLIS = 2_000L
        const val REDRAW_WAIT_MILLIS = 300L
        const val MAX_ACTIONS = 12
        const val MAX_LISTED = 10_000
        const val MAX_NOTES = 50
        val UPDATE_INTERVAL = 50.milliseconds
        val NOTHING = JsonArray(emptyList())
    }
}
