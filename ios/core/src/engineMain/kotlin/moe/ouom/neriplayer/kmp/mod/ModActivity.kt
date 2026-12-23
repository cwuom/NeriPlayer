package moe.ouom.neriplayer.kmp.mod

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.trace.TraceEntry
import moe.ouom.neriplayer.mod.trace.TraceGroup
import moe.ouom.neriplayer.mod.trace.TraceKind
import moe.ouom.neriplayer.mod.trace.TraceResult

/** 用来筛选的几类 */
enum class ModDeedGroup { NETWORK, DATA, CHANGE, SCREEN, CALLED, APP }

enum class ModDeedKind { CALL, EVENT, REQUEST, MEDIA, HOST, APP }

enum class ModDeedResult { DONE, REFUSED, FAILED, CANCELLED }

/**
 * 模组做过的一件事。[name] 是 `library.add` 这样的技术名称，界面换成一句平常话
 *
 * [title] 是模组自己起过名字的菜单和按钮，[about] 是接口大全里的说明，界面不认识 [name] 时才用。
 * 接连发生的同一件事合并成一条，[count] 是次数，[tookMicros] 是总用时
 */
data class ModDeed(
    val id: Long, val kind: ModDeedKind, val group: ModDeedGroup, val name: String, val title: String?, val about: String?, val right: String?,
    val subject: String?, val place: String?, val songs: Int, val isOn: Boolean?, val result: ModDeedResult, val problem: String?,
    val cause: String?, val causeTitle: String?, val causeAbout: String?, val isTrial: Boolean, val sinceMs: Long, val untilMs: Long, val count: Int, val tookMicros: Long,
    /** 真的连到了 [subject] 这个网站 */
    val isReached: Boolean
)

/** 每个模组做过什么。只在页面开着时才整理，内容、网址参数和登录信息从不记录 */
class ModActivity internal constructor(
    private val manager: ModManager, private val ui: CoroutineScope, private val isShown: StateFlow<Boolean>, private val readManual: () -> ApiManual
) {
    private val manual by lazy { runCatching(readManual).getOrNull() }

    /** 新的在前，每秒看一次有没有变化。应用在后台时不看 */
    fun observe(id: String, onChange: (List<ModDeed>) -> Unit): Subscription = Subscription(ui.launch {
        val view = manager.traces.view(id)
        while (true) {
            isShown.first { it }
            withContext(Dispatchers.Default) { view.refresh()?.map { deed(id, it) } }?.let(onChange)
            delay(REFRESH_MS)
        }
    })

    @Throws(NeriException::class, CancellationException::class)
    suspend fun clear(id: String) = modGuarded { manager.traces.clear(id) }

    private fun deed(id: String, entry: TraceEntry) = ModDeed(
        entry.id, ModDeedKind.entries[entry.kind.ordinal], ModDeedGroup.entries[entry.group.ordinal], entry.name,
        title = if (entry.kind == TraceKind.Call) named(id, entry.name) else null, about = about(entry.name), right = entry.permission,
        subject = entry.subject, place = entry.place, songs = entry.items, isOn = entry.on, result = ModDeedResult.entries[entry.result.ordinal],
        problem = entry.problem, cause = entry.cause, causeTitle = entry.cause?.let { named(id, it) }, causeAbout = entry.cause?.let(::about),
        isTrial = entry.trial, sinceMs = entry.since, untilMs = entry.until, count = entry.count, tookMicros = entry.micros, isReached = entry.reached
    )

    /** 模组自己起过名字的：菜单和按钮 */
    private fun named(id: String, name: String): String? {
        val mod = manager.find(id) ?: return null
        val key = name.substringAfter('.')
        return when (name.substringBefore('.')) {
            "menu" -> mod.contributions.menu.firstOrNull { it.id == key }?.title ?: key
            "button" -> mod.manifest.settings.firstOrNull { it.key == key }?.title ?: key
            "task" -> key
            else -> null
        }
    }

    /** 接口大全里的说明只取第一小句，后面讲的是怎么写 */
    private fun about(name: String): String? {
        val topic = manual?.let { it.find(name) ?: it.find("neri." + (SCRIPT_NAMES[name] ?: name)) } ?: return null
        return topic.about.substringBefore(". ").split(CLAUSE_END).first().trim().ifEmpty { null }
    }

    private companion object {
        const val REFRESH_MS = 1_000L
        val CLAUSE_END = Regex("[，。：；（,:;(]")

        /** 向脚本暴露的名字和请求里的名字不一样的几个 */
        val SCRIPT_NAMES = mapOf("player.repeat" to "player.setRepeat", "player.shuffle" to "player.setShuffle", "player.speed" to "player.setSpeed")

        init {
            // 两边按顺序对应，那边多了一类时这里要跟着加
            check(ModDeedKind.entries.size == TraceKind.entries.size && ModDeedGroup.entries.size == TraceGroup.entries.size && ModDeedResult.entries.size == TraceResult.entries.size)
        }
    }
}
